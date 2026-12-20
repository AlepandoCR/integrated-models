'use strict';

/**
 * The sheet: one small-multiple panel per (bone, channel), every channel against the same tick axis.
 *
 * <h2>What the chart is for, which decides its form</h2>
 * The question is change-over-time per channel, so the form is a line chart; there are many channels
 * and they share one axis, so the arrangement is small multiples rather than one crowded plot. Each
 * panel carries at most three series — the three rotation axes, or the three scale components — and
 * the same hue means the same axis in every panel on the sheet: blue is X (pitch), orange is Y (yaw),
 * aqua is Z (roll). Colour therefore follows the entity and never its rank, so adding a track cannot
 * repaint anything.
 *
 * <h2>The two lines, and why both are drawn</h2>
 * The solid line is what the FILE says — the curve the simulation computes, sampled far finer than it
 * is ever sent. The dashed line is what the CLIENT draws: the emission samples joined by straight
 * segments, because a display entity consumes its pending-update flags once per client tick and
 * interpolates linearly between them. An author cannot see the difference between those two on a
 * server, and the difference is the whole of what the emission cadence buys and costs. Each panel's
 * caption states the worst gap between them in the channel's own unit.
 *
 * <h2>Colour</h2>
 * Three categorical slots, in the published order, validated all-pairs in both modes (the small-
 * multiple pairlist): light `#2a78d6 #eb6834 #1baf7a`, dark `#3987e5 #d95926 #199e70`. Light-mode
 * aqua sits below 3:1 on the surface, so the relief rule applies and every drawn series carries a
 * visible direct label at the right edge — which it would anyway, since a legend box per panel on a
 * thirty-panel sheet is worse than naming the line.
 *
 * A boolean channel is a STATE and not an identity, so it gets no hue at all: it is a step line in
 * primary ink over a 12% band. A tint channel is painted in the colour it is carrying, because there
 * the colour IS the datum, and the hex is printed beside it so the encoding never stands alone.
 */

const { CHANNEL_SHAPE, sample, phaseOf, weight, isLive } = require('./animation');

const SHEET_WIDTH = 1020;
const PLOT_LEFT = 164;
const PLOT_RIGHT = 892;
const PANEL_HEIGHT = 118;
const STEP_HEIGHT = 58;
const PANEL_GAP = 12;
const BONE_GAP = 22;
const TOP = 112;

/** Axis identity → categorical slot. Blue is X, orange is Y, aqua is Z, in every panel. */
const AXIS_SLOT = [1, 2, 3];

function escapeText(text) {
  return String(text)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function round(value) {
  return Math.round(value * 100) / 100;
}

/** The style block: roles as custom properties, dark mode selected rather than flipped. */
function style() {
  return `  <style>
    .sheet {
      color-scheme: light;
      --surface:   #fcfcfb;
      --ink:       #0b0b0b;
      --ink-2:     #52514e;
      --muted:     #898781;
      --grid:      #e1e0d9;
      --axis:      #c3c2b7;
      --series-1:  #2a78d6;
      --series-2:  #eb6834;
      --series-3:  #1baf7a;
      --warning:   #fab219;
      --critical:  #d03b3b;
      --band:      rgba(11,11,11,0.12);
    }
    @media (prefers-color-scheme: dark) {
      :root:where(:not([data-theme="light"])) .sheet {
        color-scheme: dark;
        --surface:   #1a1a19;
        --ink:       #ffffff;
        --ink-2:     #c3c2b7;
        --muted:     #898781;
        --grid:      #2c2c2a;
        --axis:      #383835;
        --series-1:  #3987e5;
        --series-2:  #d95926;
        --series-3:  #199e70;
        --band:      rgba(255,255,255,0.14);
      }
    }
    :root[data-theme="dark"] .sheet {
      color-scheme: dark;
      --surface:   #1a1a19;
      --ink:       #ffffff;
      --ink-2:     #c3c2b7;
      --muted:     #898781;
      --grid:      #2c2c2a;
      --axis:      #383835;
      --series-1:  #3987e5;
      --series-2:  #d95926;
      --series-3:  #199e70;
      --band:      rgba(255,255,255,0.14);
    }
    .sheet { font-family: system-ui, -apple-system, "Segoe UI", sans-serif; }
    .bg      { fill: var(--surface); }
    .title   { fill: var(--ink);    font-size: 17px; font-weight: 600; }
    .sub     { fill: var(--ink-2);  font-size: 11.5px; }
    .bone    { fill: var(--ink);    font-size: 12.5px; font-weight: 600; }
    .chan    { fill: var(--ink-2);  font-size: 11px; }
    .tick    { fill: var(--muted);  font-size: 10px; font-variant-numeric: tabular-nums; }
    .cap     { fill: var(--muted);  font-size: 10px; }
    .warn    { fill: var(--critical); font-size: 10px; font-weight: 600; }
    .grid    { stroke: var(--grid); stroke-width: 1; }
    .axis    { stroke: var(--axis); stroke-width: 1; }
    .zero    { stroke: var(--axis); stroke-width: 1; stroke-dasharray: 2 3; }
    .curve   { fill: none; stroke-width: 2; stroke-linejoin: round; stroke-linecap: round; }
    .client  { fill: none; stroke-width: 1.5; stroke-dasharray: 5 4; opacity: 0.85; }
    .flat    { stroke: var(--muted); stroke-width: 1; stroke-dasharray: 1 4; }
    .lab     { font-size: 10.5px; font-weight: 600; }
    .key     { stroke: var(--surface); stroke-width: 1.5; }
    .band    { fill: var(--band); }
    .state   { fill: none; stroke: var(--ink); stroke-width: 2; stroke-linejoin: miter; }
    .s1 { stroke: var(--series-1); } .l1 { fill: var(--series-1); } .f1 { fill: var(--series-1); }
    .s2 { stroke: var(--series-2); } .l2 { fill: var(--series-2); } .f2 { fill: var(--series-2); }
    .s3 { stroke: var(--series-3); } .l3 { fill: var(--series-3); } .f3 { fill: var(--series-3); }
  </style>`;
}

/** One panel's worth of geometry. */
function scales(top, height, duration, lo, hi) {
  const x = (tick) => PLOT_LEFT + (PLOT_RIGHT - PLOT_LEFT) * (duration === 0 ? 0 : tick / duration);
  const span = hi - lo === 0 ? 1 : hi - lo;
  const y = (value) => top + height - (height * (value - lo)) / span;
  return { x, y };
}

/** The emission instants inside `[0, duration]`, in ticks. */
function emissionTicks(duration, interval) {
  const out = [];
  for (let tick = 0; tick <= duration + 1e-9; tick += interval) {
    out.push(Math.min(tick, duration));
  }
  if (out[out.length - 1] !== duration) {
    out.push(duration);
  }
  return out;
}

/**
 * A continuous channel's panel.
 *
 * Only the axes that actually move are drawn. A constant axis becomes one muted dotted rule with its
 * value as a direct label: drawing three flat lines on top of each other would spend the panel's
 * whole visual budget saying nothing, and hiding a constant axis entirely would leave an author
 * unable to tell "not animated" from "animated to zero".
 */
function continuousPanel(track, channel, context, top) {
  const { animation, interval, stoppedAt } = context;
  const shape = CHANNEL_SHAPE[channel.channel];
  const duration = context.span;
  const marks = [];

  // Sample the authored curve finely enough that an easing reads as a curve.
  const resolution = Math.max(240, duration * 4);
  const authored = [];
  for (let step = 0; step <= resolution; step++) {
    const elapsed = (duration * step) / resolution;
    const w = weight(animation, elapsed, stoppedAt);
    const value = sample(channel, phaseOf(animation, elapsed));
    authored.push({
      elapsed,
      value: value.map((component) => track.blend === 'replace' && channel.channel === 'rotate'
        ? component * w
        : (channel.channel === 'scale' ? 1 + (component - 1) * w : component * w)),
    });
  }

  const emissions = emissionTicks(duration, interval).map((elapsed) => {
    const w = weight(animation, elapsed, stoppedAt);
    const value = sample(channel, phaseOf(animation, elapsed));
    return {
      elapsed,
      value: value.map((component) => channel.channel === 'scale'
        ? 1 + (component - 1) * w
        : component * w),
    };
  });

  const moving = [];
  const constants = [];
  for (let axis = 0; axis < shape.axes.length; axis++) {
    const values = authored.map((point) => point.value[axis]);
    const lo = Math.min(...values);
    const hi = Math.max(...values);
    if (hi - lo < 1e-6) {
      constants.push({ axis, value: values[0] });
    } else {
      moving.push(axis);
    }
  }

  let lo = Math.min(...authored.flatMap((point) => moving.map((axis) => point.value[axis])),
    shape.neutral);
  let hi = Math.max(...authored.flatMap((point) => moving.map((axis) => point.value[axis])),
    shape.neutral);
  for (const flat of constants) {
    lo = Math.min(lo, flat.value);
    hi = Math.max(hi, flat.value);
  }
  if (hi - lo < 1e-6) {
    lo -= 1;
    hi += 1;
  }
  const pad = (hi - lo) * 0.12;
  lo -= pad;
  hi += pad;

  const { x, y } = scales(top, PANEL_HEIGHT, duration, lo, hi);

  // Grid: one hairline per emission instant, which is what makes the dashed line legible as "one
  // segment per packet" rather than as an arbitrary dash pattern.
  for (const tick of emissionTicks(duration, interval)) {
    marks.push(`<line class="grid" x1="${round(x(tick))}" y1="${top}" `
      + `x2="${round(x(tick))}" y2="${top + PANEL_HEIGHT}"/>`);
  }
  marks.push(`<line class="axis" x1="${PLOT_LEFT}" y1="${top + PANEL_HEIGHT}" `
    + `x2="${PLOT_RIGHT}" y2="${top + PANEL_HEIGHT}"/>`);
  if (shape.neutral >= lo && shape.neutral <= hi) {
    marks.push(`<line class="zero" x1="${PLOT_LEFT}" y1="${round(y(shape.neutral))}" `
      + `x2="${PLOT_RIGHT}" y2="${round(y(shape.neutral))}"/>`);
  }

  for (const flat of constants) {
    marks.push(`<line class="flat" x1="${PLOT_LEFT}" y1="${round(y(flat.value))}" `
      + `x2="${PLOT_RIGHT}" y2="${round(y(flat.value))}"/>`);
  }

  let worstGap = 0;
  const labels = [];
  for (const axis of moving) {
    const slot = AXIS_SLOT[axis];
    const path = authored
      .map((point, index) => `${index === 0 ? 'M' : 'L'}${round(x(point.elapsed))} `
        + `${round(y(point.value[axis]))}`)
      .join(' ');
    marks.push(`<path class="curve s${slot}" d="${path}"/>`);

    const clientPath = emissions
      .map((point, index) => `${index === 0 ? 'M' : 'L'}${round(x(point.elapsed))} `
        + `${round(y(point.value[axis]))}`)
      .join(' ');
    marks.push(`<path class="client s${slot}" d="${clientPath}"/>`);

    // The worst gap between what the file says and what the client draws, which is the figure the
    // emission rate buys or costs. Measured against the linear reconstruction, not against the
    // nearest emission: linear is what the client actually renders between two packets.
    for (const point of authored) {
      let index = 0;
      while (index + 1 < emissions.length && emissions[index + 1].elapsed < point.elapsed) {
        index++;
      }
      const from = emissions[index];
      const to = emissions[Math.min(index + 1, emissions.length - 1)];
      const spanTicks = to.elapsed - from.elapsed;
      const u = spanTicks <= 0 ? 0 : (point.elapsed - from.elapsed) / spanTicks;
      const drawn = from.value[axis] + (to.value[axis] - from.value[axis]) * u;
      worstGap = Math.max(worstGap, Math.abs(drawn - point.value[axis]));
    }

    for (const key of channel.keys) {
      if (key.t > duration) {
        continue;
      }
      const w = weight(animation, key.t, stoppedAt);
      const value = channel.channel === 'scale'
        ? 1 + (key.value[axis] - 1) * w
        : key.value[axis] * w;
      marks.push(`<circle class="key f${slot}" cx="${round(x(key.t))}" `
        + `cy="${round(y(value))}" r="4.5">`
        + `<title>${escapeText(`${track.bone} · ${channel.channel}.${shape.axes[axis]}`)}\n`
        + `t=${key.t}  ${escapeText(shape.axes[axis])}=${round(key.value[axis])}`
        + `${shape.unit === 'deg' ? '°' : '×'}  ease=${escapeText(key.ease)}</title></circle>`);
    }

    const last = emissions[emissions.length - 1].value[axis];
    labels.push({ slot, text: shape.axes[axis], y: y(last), moving: true });
  }
  for (const flat of constants) {
    labels.push({
      slot: 0,
      text: `${shape.axes[flat.axis]} ${round(flat.value)}`,
      y: y(flat.value) + 3,
      moving: false,
    });
  }

  // The right gutter is laid out in ONE de-collided pass over every label in it — the moving series'
  // direct labels AND the constant axes' value labels together. Doing the two separately is what the
  // first version did, and it collided on every panel: a moving axis that returns to zero ends at
  // exactly the y a constant zero sits at, which is the normal shape of an animation that comes back
  // to rest. Direct labels are required rather than optional here, because light-mode aqua sits below
  // 3:1 on the chart surface and identity may therefore not rest on the hue alone.
  labels.sort((a, b) => a.y - b.y);
  for (let index = 1; index < labels.length; index++) {
    if (labels[index].y - labels[index - 1].y < 12) {
      labels[index].y = labels[index - 1].y + 12;
    }
  }
  const overflow = labels.length === 0
    ? 0
    : Math.max(0, labels[labels.length - 1].y - (top + PANEL_HEIGHT));
  for (const label of labels) {
    const placed = Math.min(Math.max(label.y - overflow, top + 9), top + PANEL_HEIGHT);
    marks.push(`<text class="${label.moving ? `lab l${label.slot}` : 'cap'}" `
      + `x="${PLOT_RIGHT + 8}" y="${round(placed)}">${escapeText(label.text)}</text>`);
  }

  marks.push(`<text class="tick" x="${PLOT_LEFT - 8}" y="${top + 9}" text-anchor="end">`
    + `${round(hi)}</text>`);
  marks.push(`<text class="tick" x="${PLOT_LEFT - 8}" y="${top + PANEL_HEIGHT}" `
    + `text-anchor="end">${round(lo)}</text>`);

  marks.push(`<text class="bone" x="24" y="${top + 12}">${escapeText(track.bone)}</text>`);
  marks.push(`<text class="chan" x="24" y="${top + 28}">${escapeText(channel.channel)}`
    + ` · ${escapeText(track.blend)}</text>`);
  const unit = shape.unit === 'deg' ? '°' : '×';
  marks.push(`<text class="cap" x="24" y="${top + 44}">client is within `
    + `${round(worstGap)}${unit}</text>`);

  return { marks, height: PANEL_HEIGHT, worstGap };
}

/** A boolean channel's panel: a step line over a band, in ink rather than in a hue. */
function booleanPanel(track, channel, context, top) {
  const { animation, stoppedAt } = context;
  const duration = context.span;
  const marks = [];
  const { x } = scales(top, STEP_HEIGHT, duration, 0, 1);
  const onY = top + 12;
  const offY = top + STEP_HEIGHT - 10;

  for (const tick of emissionTicks(duration, context.interval)) {
    marks.push(`<line class="grid" x1="${round(x(tick))}" y1="${top}" `
      + `x2="${round(x(tick))}" y2="${top + STEP_HEIGHT}"/>`);
  }
  marks.push(`<line class="axis" x1="${PLOT_LEFT}" y1="${offY}" `
    + `x2="${PLOT_RIGHT}" y2="${offY}"/>`);

  const points = [];
  const bands = [];
  let previous = null;
  let bandStart = null;
  const edges = [0, ...channel.keys.map((key) => key.t).filter((t) => t > 0 && t <= duration),
    duration];
  for (const tick of [...new Set(edges)].sort((a, b) => a - b)) {
    // Liveness, not weight: a boolean cannot be 30% on, so a stepped channel is in force for as long
    // as the animation is, blend-in included. See `resolve`.
    const value = isLive(animation, tick, stoppedAt)
      ? sample(channel, phaseOf(animation, tick))
      : false;
    if (previous !== null && value !== previous) {
      points.push([x(tick), previous ? onY : offY]);
    }
    points.push([x(tick), value ? onY : offY]);
    if (value && bandStart === null) {
      bandStart = tick;
    }
    if (!value && bandStart !== null) {
      bands.push([bandStart, tick]);
      bandStart = null;
    }
    previous = value;
  }
  if (bandStart !== null) {
    bands.push([bandStart, duration]);
  }

  for (const [from, to] of bands) {
    marks.push(`<rect class="band" x="${round(x(from))}" y="${onY}" `
      + `width="${round(Math.max(1, x(to) - x(from)))}" height="${round(offY - onY)}"/>`);
  }
  marks.push(`<path class="state" d="${points
    .map(([px, py], index) => `${index === 0 ? 'M' : 'L'}${round(px)} ${round(py)}`)
    .join(' ')}"/>`);

  for (const key of channel.keys) {
    if (key.t > duration) {
      continue;
    }
    marks.push(`<circle class="key" fill="var(--ink)" cx="${round(x(key.t))}" `
      + `cy="${key.value ? onY : offY}" r="4.5">`
      + `<title>${escapeText(`${track.bone} · ${channel.channel}`)}\n`
      + `t=${key.t}  ${key.value ? 'on' : 'off'}</title></circle>`);
  }

  marks.push(`<text class="tick" x="${PLOT_LEFT - 8}" y="${onY + 3}" text-anchor="end">on</text>`);
  marks.push(`<text class="tick" x="${PLOT_LEFT - 8}" y="${offY + 3}" text-anchor="end">off</text>`);
  marks.push(`<text class="bone" x="24" y="${top + 12}">${escapeText(track.bone)}</text>`);
  marks.push(`<text class="chan" x="24" y="${top + 28}">${escapeText(channel.channel)}`
    + ` · stepped</text>`);
  const updates = channel.keys.filter((key, index) => index === 0
    || key.value !== channel.keys[index - 1].value).length;
  // Kept short on purpose: the gutter ends where the `on`/`off` axis labels begin, and a longer
  // caption collided with them on exactly the panels this channel is used on.
  marks.push(`<text class="cap" x="24" y="${top + 44}">${updates} update`
    + `${updates === 1 ? '' : 's'}/cycle</text>`);

  return { marks, height: STEP_HEIGHT };
}

/** A tint channel's panel: the colour itself, with its hex, because the colour is the datum. */
function tintPanel(track, channel, context, top) {
  const duration = context.span;
  const marks = [];
  const { x } = scales(top, STEP_HEIGHT, duration, 0, 1);
  const bandTop = top + 14;
  const bandHeight = STEP_HEIGHT - 28;

  const edges = [...new Set([0, ...channel.keys.map((key) => key.t)
    .filter((t) => t > 0 && t <= duration), duration])].sort((a, b) => a - b);
  for (let index = 0; index + 1 < edges.length; index++) {
    const from = edges[index];
    const to = edges[index + 1];
    const value = sample(channel, phaseOf(context.animation, from));
    const width = Math.max(1, x(to) - x(from));
    if (value === 'none') {
      marks.push(`<rect x="${round(x(from))}" y="${bandTop}" width="${round(width)}" `
        + `height="${bandHeight}" fill="none" stroke="var(--axis)" stroke-width="1" `
        + `stroke-dasharray="3 3"/>`);
      marks.push(`<text class="cap" x="${round(x(from) + 5)}" y="${bandTop + bandHeight / 2 + 3}">`
        + `none</text>`);
      continue;
    }
    marks.push(`<rect x="${round(x(from))}" y="${bandTop}" width="${round(width)}" `
      + `height="${bandHeight}" fill="${escapeText(value)}" stroke="var(--surface)" `
      + `stroke-width="1"><title>t=${from}–${to}  ${escapeText(value)}</title></rect>`);
    if (width > 58) {
      marks.push(`<text class="cap" x="${round(x(from) + 5)}" `
        + `y="${bandTop + bandHeight / 2 + 3}" fill="var(--ink)">${escapeText(value)}</text>`);
    }
  }

  marks.push(`<text class="bone" x="24" y="${top + 12}">${escapeText(track.bone)}</text>`);
  marks.push(`<text class="chan" x="24" y="${top + 28}">tint · stepped</text>`);
  marks.push(`<text class="warn" x="24" y="${top + 44}">clear is an undo</text>`);

  return { marks, height: STEP_HEIGHT };
}

/**
 * Renders the whole sheet.
 *
 * @param {object} animation a read animation
 * @param {object} context `{ emissionHz, clientTickHz, stoppedAt, rig, dirtyBones, diagnostics }`
 * @returns {string} an SVG document
 */
function render(animation, context) {
  const emissionHz = context.emissionHz ?? 10;
  const clientTickHz = context.clientTickHz ?? 20;
  const interval = clientTickHz / emissionHz;
  const stoppedAt = context.stoppedAt ?? null;
  // A looping animation is drawn over two cycles, because the only way to see that a loop joins up
  // is to see the join. A one-shot is drawn over its duration plus its blend-out, if it has one.
  const span = animation.loop
    ? animation.duration * 2
    : animation.duration + (stoppedAt != null ? animation.blendOutTicks : 0);

  const inner = { animation, interval, stoppedAt, span, emissionHz };
  const body = [];
  let cursor = TOP;
  let panels = 0;

  for (const track of animation.tracks) {
    for (const channel of track.channels) {
      let panel;
      if (channel.channel === 'rotate' || channel.channel === 'scale') {
        panel = continuousPanel(track, channel, inner, cursor);
      } else if (channel.channel === 'tint') {
        panel = tintPanel(track, channel, inner, cursor);
      } else {
        panel = booleanPanel(track, channel, inner, cursor);
      }
      body.push(...panel.marks);
      cursor += panel.height + PANEL_GAP;
      panels++;
    }
    cursor += BONE_GAP - PANEL_GAP;
  }

  // The tick axis, once, at the bottom — the panels share it, which is the point of a small-multiple
  // sheet and the reason no panel carries its own.
  const axisY = cursor + 4;
  const { x } = scales(axisY, 0, span, 0, 1);
  body.push(`<line class="axis" x1="${PLOT_LEFT}" y1="${axisY}" x2="${PLOT_RIGHT}" `
    + `y2="${axisY}"/>`);
  const tickStep = Math.max(1, Math.round(span / 12 / 5) * 5);
  for (let tick = 0; tick <= span; tick += tickStep) {
    body.push(`<line class="axis" x1="${round(x(tick))}" y1="${axisY}" x2="${round(x(tick))}" `
      + `y2="${axisY + 4}"/>`);
    body.push(`<text class="tick" x="${round(x(tick))}" y="${axisY + 16}" `
      + `text-anchor="middle">${tick}</text>`);
  }
  body.push(`<text class="cap" x="${PLOT_LEFT}" y="${axisY + 32}">ticks `
    + `· vertical hairlines are emission instants at ${emissionHz} Hz `
    + `(one every ${interval} ticks)</text>`);

  const height = axisY + 54;

  const header = [];
  header.push(`<text class="title" x="24" y="34">${escapeText(animation.name)}`
    + `<tspan class="sub" dx="10">pose animation</tspan></text>`);
  const facts = [
    `rig ${animation.rig}`,
    `${animation.duration} ticks`,
    animation.loop ? 'loops' : 'one-shot',
    `priority ${animation.priority}`,
    `blend ${animation.blendInTicks}/${animation.blendOutTicks} ticks`,
    `${animation.tracks.length} track${animation.tracks.length === 1 ? '' : 's'}`,
    `${panels} channel${panels === 1 ? '' : 's'}`,
  ];
  header.push(`<text class="sub" x="24" y="54">${escapeText(facts.join('  ·  '))}</text>`);
  if (context.dirtyBones != null) {
    header.push(`<text class="sub" x="24" y="72">${escapeText(
      `emission cost: ${context.dirtyBones} of ${context.rigBones} rig bones re-emitted per pose `
      + `update while this plays — ${context.dirtyBones * emissionHz} bone transforms a second`)
    }</text>`);
  }
  // A legend is present because the rotate and scale panels carry up to three series each; it is one
  // legend for the sheet rather than one per panel, because the hue means the same thing everywhere.
  const legendY = 92;
  let legendX = 24;
  header.push(`<text class="sub" x="${legendX}" y="${legendY}">axes:</text>`);
  legendX += 40;
  ['pitch / x', 'yaw / y', 'roll / z'].forEach((name, index) => {
    header.push(`<line class="curve s${index + 1}" x1="${legendX}" y1="${legendY - 4}" `
      + `x2="${legendX + 18}" y2="${legendY - 4}"/>`);
    header.push(`<text class="sub" x="${legendX + 24}" y="${legendY}">`
      + `${escapeText(name)}</text>`);
    legendX += 24 + name.length * 6.4 + 26;
  });
  header.push(`<line class="curve" stroke="var(--ink-2)" x1="${legendX}" y1="${legendY - 4}" `
    + `x2="${legendX + 18}" y2="${legendY - 4}"/>`);
  header.push(`<text class="sub" x="${legendX + 24}" y="${legendY}">authored</text>`);
  legendX += 96;
  header.push(`<line class="client" stroke="var(--ink-2)" x1="${legendX}" y1="${legendY - 4}" `
    + `x2="${legendX + 18}" y2="${legendY - 4}"/>`);
  header.push(`<text class="sub" x="${legendX + 24}" y="${legendY}">as the client draws it</text>`);

  const description = [
    `${animation.name}: a pose animation for rig ${animation.rig}.`,
    `${animation.duration} ticks, ${animation.loop ? 'looping' : 'one-shot'}.`,
    'Solid lines are the authored curve; dashed lines are the emission samples joined linearly,',
    'which is what a display entity renders between two packets.',
  ].join(' ');

  return `<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="${SHEET_WIDTH}" height="${height}" `
    + `viewBox="0 0 ${SHEET_WIDTH} ${height}" class="sheet" role="img" `
    + `aria-label="${escapeText(animation.name)} pose animation channels">
  <desc>${escapeText(description)}</desc>
${style()}
  <rect class="bg" x="0" y="0" width="${SHEET_WIDTH}" height="${height}"/>
${header.map((mark) => `  ${mark}`).join('\n')}
${body.map((mark) => `  ${mark}`).join('\n')}
</svg>
`;
}

module.exports = { render };
