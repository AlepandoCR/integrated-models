'use strict';

/**
 * A deliberately small YAML reader: exactly the subset the pose-animation format uses, and nothing
 * else.
 *
 * It is not a general YAML parser and must not become one. The format is ours, so the grammar can be
 * closed, and a closed grammar is what lets this file REFUSE anything outside it by name instead of
 * guessing. A tool whose job is to tell an author their file is wrong may not be lenient about what
 * the file says.
 *
 * Supported:
 *   - `# comment` to end of line (outside quotes)
 *   - block mappings      `key: value`
 *   - block sequences     `- item`
 *   - nesting by indentation (spaces only; a tab is an error, because a tab's width is the reader's
 *     opinion and two readers disagreeing about indentation is a silent re-parent)
 *   - flow mappings       `{ a: 1, b: 2 }`
 *   - flow sequences      `[1, 2, 3]`
 *   - scalars: integer, float, `true`/`false`, `null`/`~`, single- or double-quoted strings, and
 *     bare strings
 *
 * Every parse error carries a 1-based line number, because the only useful thing a parser can say
 * about a file somebody is editing is where to look.
 */

class YamlError extends Error {
  constructor(message, line) {
    super(line == null ? message : `line ${line}: ${message}`);
    this.name = 'YamlError';
    this.line = line;
  }
}

/** Strips a trailing `# comment`, respecting quotes. Returns the code part only. */
function stripComment(text) {
  let quote = null;
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (quote) {
      if (ch === '\\' && quote === '"') {
        i++;
      } else if (ch === quote) {
        quote = null;
      }
      continue;
    }
    if (ch === '"' || ch === "'") {
      quote = ch;
      continue;
    }
    if (ch === '#' && (i === 0 || /\s/.test(text[i - 1]))) {
      return text.slice(0, i);
    }
  }
  return text;
}

/** One physical line, reduced to indentation depth and content. */
function scan(source) {
  const lines = [];
  source.split(/\r?\n/).forEach((raw, index) => {
    const number = index + 1;
    if (raw.includes('\t')) {
      const before = raw.slice(0, raw.indexOf('\t'));
      if (before.trim() === '') {
        throw new YamlError('indented with a tab; use spaces (a tab\'s width is the reader\'s '
          + 'opinion, so a tab silently re-parents a block)', number);
      }
    }
    const code = stripComment(raw);
    if (code.trim() === '') {
      return;
    }
    const indent = code.length - code.trimStart().length;
    lines.push({ number, indent, text: code.trim() });
  });
  return lines;
}

/** Splits `key: rest` at the first structural colon. Returns null when there is none. */
function splitKey(text) {
  let quote = null;
  let depth = 0;
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (quote) {
      if (ch === '\\' && quote === '"') {
        i++;
      } else if (ch === quote) {
        quote = null;
      }
      continue;
    }
    if (ch === '"' || ch === "'") {
      quote = ch;
      continue;
    }
    if (ch === '{' || ch === '[') {
      depth++;
      continue;
    }
    if (ch === '}' || ch === ']') {
      depth--;
      continue;
    }
    if (ch === ':' && depth === 0) {
      const after = text[i + 1];
      if (after === undefined || after === ' ') {
        return { key: text.slice(0, i).trim(), rest: text.slice(i + 1).trim() };
      }
    }
  }
  return null;
}

/** A bare or quoted scalar, typed. */
function scalar(text, line) {
  const value = text.trim();
  if (value === '') {
    return null;
  }
  if ((value.startsWith('"') && value.endsWith('"') && value.length > 1)
    || (value.startsWith("'") && value.endsWith("'") && value.length > 1)) {
    const body = value.slice(1, -1);
    return value[0] === '"' ? body.replace(/\\(.)/g, '$1') : body.replace(/''/g, "'");
  }
  // YAML 1.1 booleans, not just `true`/`false`. The server's own parser is SnakeYAML through Bukkit's
  // YamlConfiguration, which resolves `yes`, `no`, `on` and `off` to booleans as well — so `glow: yes` IS
  // true in the file an operator actually deploys, and a tool that read it as the string "yes" would
  // refuse a correct file and send its author to fix something that works. A false negative is the worse
  // direction for a visualiser, so this follows the parser that decides rather than the narrower spelling.
  // Found by the Java loader's own format suite: the engine accepted `value: yes` and this did not.
  const lowered = value.toLowerCase();
  if (['true', 'false', 'yes', 'no', 'on', 'off'].includes(lowered)) {
    return lowered === 'true' || lowered === 'yes' || lowered === 'on';
  }
  if (lowered === 'null' || value === '~') {
    return null;
  }
  if (/^[-+]?(\d+\.?\d*|\.\d+)([eE][-+]?\d+)?$/.test(value)) {
    const number = Number(value);
    if (!Number.isFinite(number)) {
      throw new YamlError(`'${value}' is not a finite number`, line);
    }
    return number;
  }
  return value;
}

/** Parses a flow mapping or flow sequence starting at `text[0]`. */
function parseFlow(text, line) {
  let index = 0;

  function skipSpace() {
    while (index < text.length && /\s/.test(text[index])) {
      index++;
    }
  }

  function readToken(stops) {
    const start = index;
    let quote = null;
    while (index < text.length) {
      const ch = text[index];
      if (quote) {
        if (ch === '\\' && quote === '"') {
          index++;
        } else if (ch === quote) {
          quote = null;
        }
        index++;
        continue;
      }
      if (ch === '"' || ch === "'") {
        quote = ch;
        index++;
        continue;
      }
      if (stops.includes(ch)) {
        break;
      }
      index++;
    }
    return text.slice(start, index);
  }

  function parseValue() {
    skipSpace();
    if (text[index] === '{') {
      return parseMap();
    }
    if (text[index] === '[') {
      return parseList();
    }
    return scalar(readToken([',', '}', ']']), line);
  }

  function parseMap() {
    index++; // '{'
    const out = {};
    skipSpace();
    if (text[index] === '}') {
      index++;
      return out;
    }
    for (;;) {
      skipSpace();
      const key = readToken([':', ',', '}']).trim();
      if (text[index] !== ':') {
        throw new YamlError(`flow mapping entry '${key}' has no ':'`, line);
      }
      index++;
      out[String(scalar(key, line))] = parseValue();
      skipSpace();
      if (text[index] === ',') {
        index++;
        continue;
      }
      if (text[index] === '}') {
        index++;
        return out;
      }
      throw new YamlError('unterminated flow mapping', line);
    }
  }

  function parseList() {
    index++; // '['
    const out = [];
    skipSpace();
    if (text[index] === ']') {
      index++;
      return out;
    }
    for (;;) {
      out.push(parseValue());
      skipSpace();
      if (text[index] === ',') {
        index++;
        continue;
      }
      if (text[index] === ']') {
        index++;
        return out;
      }
      throw new YamlError('unterminated flow sequence', line);
    }
  }

  const value = parseValue();
  skipSpace();
  if (index !== text.length) {
    throw new YamlError(`trailing text after a flow value: '${text.slice(index)}'`, line);
  }
  return value;
}

/** A scalar, a flow collection, or null for "the block below me is the value". */
function inlineValue(text, line) {
  if (text === '') {
    return { deferred: true };
  }
  if (text[0] === '{' || text[0] === '[') {
    return { deferred: false, value: parseFlow(text, line) };
  }
  return { deferred: false, value: scalar(text, line) };
}

/**
 * Parses the block at `indent` starting at `lines[cursor]`.
 *
 * @returns {{ value: any, cursor: number }}
 */
function parseBlock(lines, cursor, indent) {
  const first = lines[cursor];
  if (first.text.startsWith('- ') || first.text === '-') {
    return parseSequence(lines, cursor, indent);
  }
  if (first.text[0] === '{' || first.text[0] === '[') {
    // `bone:` followed by an indented `{}` on its own line, which the shipped rig files use for a
    // bone with no options. One flow collection is the whole value of the key above it.
    return { value: parseFlow(first.text, first.number), cursor: cursor + 1 };
  }
  return parseMapping(lines, cursor, indent);
}

function parseMapping(lines, cursor, indent) {
  const out = {};
  let at = cursor;
  while (at < lines.length && lines[at].indent === indent) {
    const line = lines[at];
    if (line.text.startsWith('- ')) {
      throw new YamlError('a sequence item where a mapping key was expected', line.number);
    }
    const split = splitKey(line.text);
    if (split === null) {
      throw new YamlError(`'${line.text}' is not 'key: value'`, line.number);
    }
    const key = String(scalar(split.key, line.number));
    if (Object.prototype.hasOwnProperty.call(out, key)) {
      throw new YamlError(`duplicate key '${key}'`, line.number);
    }
    const inline = inlineValue(split.rest, line.number);
    if (!inline.deferred) {
      out[key] = inline.value;
      at++;
      continue;
    }
    const next = at + 1;
    if (next < lines.length && lines[next].indent > indent) {
      const nested = parseBlock(lines, next, lines[next].indent);
      out[key] = nested.value;
      at = nested.cursor;
      continue;
    }
    out[key] = null;
    at++;
  }
  if (at < lines.length && lines[at].indent > indent) {
    throw new YamlError('unexpected extra indentation', lines[at].number);
  }
  return { value: out, cursor: at };
}

function parseSequence(lines, cursor, indent) {
  const out = [];
  let at = cursor;
  while (at < lines.length && lines[at].indent === indent && lines[at].text.startsWith('-')) {
    const line = lines[at];
    const body = line.text === '-' ? '' : line.text.slice(2).trim();
    if (body === '') {
      const next = at + 1;
      if (next >= lines.length || lines[next].indent <= indent) {
        throw new YamlError('a sequence item with nothing in it', line.number);
      }
      const nested = parseBlock(lines, next, lines[next].indent);
      out.push(nested.value);
      at = nested.cursor;
      continue;
    }
    if (body[0] === '{' || body[0] === '[') {
      out.push(parseFlow(body, line.number));
      at++;
      continue;
    }
    const split = splitKey(body);
    if (split === null) {
      out.push(scalar(body, line.number));
      at++;
      continue;
    }
    // `- key: value` opens a mapping whose indentation is the column the key starts at.
    const keyIndent = indent + 2;
    const synthetic = [{ number: line.number, indent: keyIndent, text: body }];
    let scan = at + 1;
    while (scan < lines.length && lines[scan].indent >= keyIndent
      && !(lines[scan].indent === indent && lines[scan].text.startsWith('-'))) {
      synthetic.push(lines[scan]);
      scan++;
    }
    const nested = parseMapping(synthetic, 0, keyIndent);
    out.push(nested.value);
    at = scan;
  }
  return { value: out, cursor: at };
}

/**
 * Parses a whole document, which this format requires to be one mapping.
 *
 * @param {string} source the file's text
 * @returns {object}
 */
function parse(source) {
  const lines = scan(source);
  if (lines.length === 0) {
    return {};
  }
  const baseIndent = lines[0].indent;
  if (baseIndent !== 0) {
    throw new YamlError('the document starts indented', lines[0].number);
  }
  const parsed = parseBlock(lines, 0, 0);
  if (parsed.cursor !== lines.length) {
    throw new YamlError('could not read the rest of the document', lines[parsed.cursor].number);
  }
  if (Array.isArray(parsed.value) || typeof parsed.value !== 'object' || parsed.value === null) {
    throw new YamlError('the document is not a mapping', 1);
  }
  return parsed.value;
}

module.exports = { parse, YamlError };
