#!/usr/bin/env node
'use strict';

/**
 * Reads a pose-animation YAML, refuses it or reports it, writes an SVG of every channel, and prints
 * the resolved pose at a handful of sampled instants.
 *
 * This is a TOOL, not product code. It exists because the format cannot be validated without it: an
 * animation authored from a terse description is a set of numbers nobody can read, and the only
 * honest way to review one before a client exists is to plot it and read the pose out.
 *
 * Usage:
 *   node tools/pose-animation/visualise.js <file.yml> [options]
 *
 * Options:
 *   --rig <path>        the rig to check against. Defaults to rigs/<the file's `rig` key>.yml
 *   --out <dir>         where to write the SVG. Default tools/pose-animation/out
 *   --samples <n>       rows in the pose table. Default 9
 *   --emission-hz <n>   the emission rate the checks and the client line are computed at. Default 10
 *   --stop-at <ticks>   render a stop at this tick, so the blend-out is visible
 *   --ownership <name>  the animation-ownership policy in force: renderer | compose | override
 *   --check             diagnostics only; no SVG, no table
 *   --no-svg            table and diagnostics only
 *   --dump              print the canonical keyframe dump and nothing else; see lib/dump.js
 */

const fs = require('fs');
const path = require('path');

const animations = require('./lib/animation');
const { readRig, subtreeOf } = require('./lib/rig');
const { render } = require('./lib/svg');
const { dump } = require('./lib/dump');

const REPO = path.resolve(__dirname, '..', '..');

function fail(message) {
  process.stderr.write(`visualise: ${message}\n`);
  process.exit(2);
}

function parseArguments(argv) {
  const options = {
    file: null,
    rig: null,
    out: path.join(__dirname, 'out'),
    samples: 9,
    emissionHz: 10,
    stopAt: null,
    ownership: null,
    check: false,
    svg: true,
    dump: false,
  };
  for (let index = 0; index < argv.length; index++) {
    const argument = argv[index];
    const next = () => {
      index++;
      if (index >= argv.length) {
        fail(`${argument} needs a value`);
      }
      return argv[index];
    };
    switch (argument) {
      case '--rig': options.rig = next(); break;
      case '--out': options.out = next(); break;
      case '--samples': options.samples = Number(next()); break;
      case '--emission-hz': options.emissionHz = Number(next()); break;
      case '--stop-at': options.stopAt = Number(next()); break;
      case '--ownership': options.ownership = animations.canonical(next()); break;
      case '--check': options.check = true; break;
      case '--dump': options.dump = true; break;
      case '--no-svg': options.svg = false; break;
      case '-h':
      case '--help':
        process.stdout.write(fs.readFileSync(__filename, 'utf8')
          .split('\n').slice(4, 28).map((line) => line.replace(/^ \* ?/, '')).join('\n') + '\n');
        process.exit(0);
        break;
      default:
        if (argument.startsWith('-')) {
          fail(`unknown option ${argument}`);
        }
        if (options.file !== null) {
          fail('more than one file given; this tool reads one animation at a time');
        }
        options.file = argument;
    }
  }
  if (options.file === null) {
    fail('no file given. Try --help.');
  }
  return options;
}

function pad(text, width) {
  const value = String(text);
  return value.length >= width ? value : value + ' '.repeat(width - value.length);
}

function padLeft(text, width) {
  const value = String(text);
  return value.length >= width ? value : ' '.repeat(width - value.length) + value;
}

function number(value, digits = 2) {
  return Number.isFinite(value) ? value.toFixed(digits) : String(value);
}

function main() {
  const options = parseArguments(process.argv.slice(2));
  const file = path.resolve(options.file);
  if (!fs.existsSync(file)) {
    fail(`${file} does not exist`);
  }
  const source = fs.readFileSync(file, 'utf8');
  const fallbackName = path.basename(file).replace(/\.ya?ml$/i, '');

  const { animation, diagnostics } = animations.read(source, fallbackName);

  if (options.dump) {
    // Nothing but the dump reaches stdout, so the command can be redirected straight into the test
    // fixture the Java loader is asserted against. Deliberately before the rig is read: the dump is of
    // what the FILE says, and the rig-dependent checks cannot change one byte of it.
    if (animation === null) {
      for (const entry of diagnostics.errors) {
        process.stderr.write(`  ERROR  ${entry.where === null ? 'the file' : entry.where}\n`
          + `         ${entry.message}\n`);
      }
      process.exit(1);
    }
    process.stdout.write(dump(animation));
    process.exit(0);
  }

  let rig = null;
  if (animation !== null) {
    const rigPath = options.rig !== null
      ? path.resolve(options.rig)
      : path.join(REPO, 'rigs', `${animation.rig}.yml`);
    if (fs.existsSync(rigPath)) {
      const read = readRig(fs.readFileSync(rigPath, 'utf8'), animation.rig);
      rig = read.rig;
      for (const problem of read.problems) {
        diagnostics.warn(`rig '${path.basename(rigPath)}'`, problem);
      }
    } else {
      diagnostics.warn(null, `rig '${animation.rig}' was not found at ${rigPath}, so the bone `
        + 'names, the animation-ownership policy and the emission cost were not checked');
    }
    const ownership = options.ownership
      ?? (rig !== null && rig.animationOwnership !== null ? rig.animationOwnership : 'renderer');
    animations.check(animation, {
      emissionHz: options.emissionHz,
      rig,
      animationOwnership: ownership,
    }, diagnostics);
  }

  const lines = [];
  lines.push('');
  lines.push(`  ${fallbackName}  —  ${path.relative(REPO, file).replace(/\\/g, '/')}`);
  lines.push('');

  if (diagnostics.entries.length === 0) {
    lines.push('  diagnostics: none');
  } else {
    for (const entry of diagnostics.entries) {
      const tag = entry.severity === 'error' ? 'ERROR  ' : 'warning';
      const where = entry.where === null ? 'the file' : entry.where;
      lines.push(`  ${tag}  ${where}`);
      for (const chunk of wrap(entry.message, 94)) {
        lines.push(`           ${chunk}`);
      }
    }
  }
  lines.push('');

  if (animation === null) {
    process.stdout.write(lines.join('\n') + '\n');
    process.stderr.write('  refused: the errors above have to be fixed before this file means '
      + 'anything.\n\n');
    process.exit(1);
  }

  // The emission cost, which is the figure an author needs before animating a bone near the root:
  // dirty tracking propagates DOWN, so moving one bone re-emits its whole rig subtree.
  let dirtyBones = null;
  let rigBones = null;
  if (rig !== null) {
    const moved = animation.tracks
      .filter((track) => track.channels.some((channel) => channel.channel === 'rotate'
        || channel.channel === 'scale'))
      .map((track) => track.bone);
    dirtyBones = subtreeOf(rig, moved).size;
    rigBones = rig.bones.size;
  }

  if (!options.check) {
    lines.push(`  rig          ${animation.rig}`
      + (rig === null ? '  (not read)' : `  (${rigBones} bones)`));
    lines.push(`  duration     ${animation.duration} ticks`
      + (animation.duration !== animation.lastKey
        ? `  (last keyframe t=${animation.lastKey}; holds for `
          + `${animation.duration - animation.lastKey} more)`
        : ''));
    lines.push(`  loop         ${animation.loop}`);
    lines.push(`  priority     ${animation.priority}`);
    lines.push(`  blend        ${animation.blendInTicks} in / ${animation.blendOutTicks} out`);
    if (dirtyBones !== null) {
      lines.push(`  emission     ${dirtyBones} bone(s) dirtied per pose update `
        + `= ${dirtyBones * options.emissionHz} transforms/s at ${options.emissionHz} Hz`);
    }
    lines.push('');
    lines.push(...poseTable(animation, options));
  }

  process.stdout.write(lines.join('\n') + '\n');

  if (options.svg && !options.check) {
    fs.mkdirSync(options.out, { recursive: true });
    const target = path.join(options.out, `${fallbackName}.svg`);
    fs.writeFileSync(target, render(animation, {
      emissionHz: options.emissionHz,
      stoppedAt: options.stopAt,
      dirtyBones,
      rigBones,
    }), 'utf8');
    process.stdout.write(`  wrote ${path.relative(REPO, target).replace(/\\/g, '/')}\n\n`);
  }

  process.exit(diagnostics.hasErrors ? 1 : 0);
}

/** The resolved pose at `samples` instants, one row per instant and one column group per track. */
function poseTable(animation, options) {
  const lines = [];
  const span = animation.loop
    ? animation.duration * 2
    : animation.duration + (options.stopAt != null ? animation.blendOutTicks : 0);
  const samples = Math.max(2, Math.min(40, Math.round(options.samples)));

  const boneWidth = Math.max(10, ...animation.tracks.map((track) => track.bone.length));

  for (let index = 0; index < samples; index++) {
    const elapsed = Math.round((span * index) / (samples - 1));
    const resolved = animations.resolve(animation, elapsed, options.stopAt);
    lines.push(`  t = ${padLeft(elapsed, 4)}   phase ${padLeft(number(resolved.phase, 1), 6)}`
      + `   weight ${number(resolved.weight, 3)}`);
    for (const [bone, entry] of resolved.bones) {
      const parts = [];
      if (entry.rotate !== null) {
        parts.push(`rotate ${entry.blend === 'replace' ? '=' : '+'}`
          + `[${entry.rotate.map((value) => padLeft(number(value, 1), 7)).join(' ')}]°`);
      }
      if (entry.scale !== null) {
        parts.push(`scale ×[${entry.scale.map((value) => number(value, 3)).join(' ')}]`);
      }
      if (entry.glow !== null) {
        parts.push(`glow ${entry.glow ? 'on' : 'off'}`);
      }
      if (entry.visible !== null) {
        parts.push(`visible ${entry.visible}`);
      }
      if (entry.tint !== null) {
        parts.push(`tint ${entry.tint}`);
      }
      lines.push(`             ${pad(bone, boneWidth)}  ${parts.join('   ')}`);
    }
    lines.push('');
  }
  return lines;
}

function wrap(text, width) {
  const words = String(text).split(/\s+/);
  const out = [];
  let line = '';
  for (const word of words) {
    if (line === '') {
      line = word;
    } else if (line.length + 1 + word.length <= width) {
      line += ` ${word}`;
    } else {
      out.push(line);
      line = word;
    }
  }
  if (line !== '') {
    out.push(line);
  }
  return out;
}

main();
