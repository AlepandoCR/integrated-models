'use strict';

/**
 * The pose-animation format: reading it, refusing it, and evaluating it.
 *
 * This file is the executable half of `docs/pose-animations.md`. Where the two disagree, one of them
 * is a defect — the point of a visualiser is that the semantics can be checked without a client, so
 * the easing curves, the hold-before-first-key rule, the blend weight and the neutral values are all
 * written out here as arithmetic rather than described.
 *
 * Nothing in here is production Java and nothing here runs on a server. It exists so that an author
 * (human or agent) can see what a file means before anybody writes the engine that executes it.
 */

const { parse } = require('./yaml');

// ---------------------------------------------------------------------------------------------
// The format's vocabulary
// ---------------------------------------------------------------------------------------------

/** Channels whose value the client can interpolate: they ride in the per-bone display transform. */
const CONTINUOUS_CHANNELS = ['rotate', 'scale'];

/** Channels that are a renderer state change: one update per transition, never interpolated. */
const STEPPED_CHANNELS = ['glow', 'visible', 'tint'];

const CHANNELS = [...CONTINUOUS_CHANNELS, ...STEPPED_CHANNELS];

const TOP_LEVEL_KEYS = [
  'name', 'rig', 'model', 'duration', 'loop', 'priority', 'blendinticks', 'blendoutticks', 'tracks',
];

const TRACK_KEYS = ['blend', ...CHANNELS];

const BLEND_MODES = ['add', 'replace'];

/**
 * The easings, as the arithmetic rather than as a word.
 *
 * `u` is the normalised position inside a segment, in `[0, 1]`. There is deliberately no spline:
 * a Catmull-Rom segment overshoots, and an overshoot on a bone angle can leave the per-axis
 * `AxisLimits` the rig declared, which the solver then clamps — a visible hitch the file does not
 * describe. An author who wants overshoot writes it as a keyframe, which is explicit and bounded.
 */
const EASINGS = {
  'linear': (u) => u,
  'step': () => 0,
  'easein': (u) => u * u,
  'easeout': (u) => 1 - (1 - u) * (1 - u),
  'easeinout': (u) => u * u * (3 - 2 * u),
};

const EASING_HELP = 'linear, step, ease-in, ease-out, ease-in-out';

/** Per-channel axis names and the value each axis takes when a keyframe does not mention it. */
const CHANNEL_SHAPE = {
  rotate: { axes: ['pitch', 'yaw', 'roll'], neutral: 0, unit: 'deg' },
  scale: { axes: ['x', 'y', 'z'], neutral: 1, unit: 'x' },
};

// ---------------------------------------------------------------------------------------------
// Key canonicalisation — the same rule RigFileReader applies
// ---------------------------------------------------------------------------------------------

/** Lower-cased with `-` and `_` stripped, so `blend-in-ticks` and `blendInTicks` are one key. */
function canonical(key) {
  return String(key).trim().toLowerCase().replace(/[-_]/g, '');
}

/**
 * The renderer bone-identifier tag prefixes `Rig.normalise` strips, verbatim from `Rig.RENDERER_TAGS`.
 *
 * A rigger adds and removes these in Blockbench without telling anybody, so the engine matches a bone on
 * the BARE name. Kept as a copy rather than derived, because this tool reads no Java — and named here so
 * that a reader who finds the two lists differing knows which one is authoritative.
 */
const RENDERER_TAGS = new Set([
  'h', 'hi', 'b', 'ob', 'p', 'sp', 'tag', 'mtag', 'ptag', 'glow',
  'pli', 'li', 'pri', 'ri', 'ph', 'pra', 'prfa', 'pla', 'plfa', 'phip',
  'pw', 'pc', 'prl', 'prfl', 'pll', 'plfl',
]);

/**
 * A BONE name in the form the rig keys on, which is NOT `canonical`.
 *
 * `Rig.normalise` lower-cases and strips tag prefixes and **keeps separators**, where this format's own
 * keys have their separators stripped. The asymmetry is deliberate in the engine and has to be reproduced
 * here: a key is ours to interpret, while a bone name has to match a bone in a model this plugin does not
 * own, and the renderer matches the bare name case-insensitively and no more. Stripping `_` here would let
 * this tool resolve `cloth_left` against a rig bone called `clothleft` and report a match the engine would
 * not make — a file this says is correct and that animates nothing.
 *
 * This file used `canonical` for bone names until the Java loader's own normalisation made the difference
 * visible. No rig shipped today carries a tag prefix, so the disagreement was latent rather than observed.
 */
function normaliseBone(name) {
  let normalised = String(name).trim().toLowerCase();
  let separator = normalised.indexOf('_');
  while (separator > 0 && RENDERER_TAGS.has(normalised.slice(0, separator))) {
    normalised = normalised.slice(separator + 1);
    separator = normalised.indexOf('_');
  }
  return normalised;
}

/** A mapping re-keyed canonically, keeping the author's spelling for diagnostics. */
function canonicalise(mapping) {
  const out = new Map();
  for (const [key, value] of Object.entries(mapping ?? {})) {
    out.set(canonical(key), { authored: key, value });
  }
  return out;
}

// ---------------------------------------------------------------------------------------------
// Diagnostics
// ---------------------------------------------------------------------------------------------

class Diagnostics {
  constructor(source) {
    this.source = source;
    this.entries = [];
  }

  error(where, message) {
    this.entries.push({ severity: 'error', where, message });
  }

  warn(where, message) {
    this.entries.push({ severity: 'warning', where, message });
  }

  get hasErrors() {
    return this.entries.some((entry) => entry.severity === 'error');
  }

  get errors() {
    return this.entries.filter((entry) => entry.severity === 'error');
  }

  get warnings() {
    return this.entries.filter((entry) => entry.severity === 'warning');
  }
}

// ---------------------------------------------------------------------------------------------
// Reading
// ---------------------------------------------------------------------------------------------

function isFiniteNumber(value) {
  return typeof value === 'number' && Number.isFinite(value);
}

function readHex(value) {
  if (typeof value !== 'string') {
    return null;
  }
  const text = value.trim().toLowerCase();
  if (text === 'none' || text === 'clear') {
    return 'none';
  }
  const match = /^#?([0-9a-f]{6})$/.exec(text);
  return match === null ? null : `#${match[1]}`;
}

/**
 * Reads one keyframe of a continuous channel.
 *
 * Every axis a keyframe does not name takes the channel's neutral value — zero for a rotation and
 * one for a scale. A keyframe is a POSE of its channel, not a patch on the previous one: "hold the
 * previous value" would make a channel's meaning depend on keyframe order in a way nothing on screen
 * could show, which is precisely the class of mistake this tool exists to make visible.
 */
function readContinuousKey(raw, channel, where, diagnostics) {
  const shape = CHANNEL_SHAPE[channel];
  const entries = canonicalise(raw);
  const known = ['t', 'ease', 'value', ...shape.axes];
  for (const [key, held] of entries) {
    if (!known.includes(key)) {
      diagnostics.warn(where, `unknown keyframe key '${held.authored}'; known keys are `
        + `t, ease, value, ${shape.axes.join(', ')}`);
    }
  }

  const tick = entries.get('t')?.value;
  if (!isFiniteNumber(tick) || !Number.isInteger(tick) || tick < 0) {
    diagnostics.error(where, `'t' must be a whole number of ticks at or above zero, got `
      + `${JSON.stringify(tick)}`);
    return null;
  }

  const easeRaw = entries.get('ease')?.value;
  let ease = 'linear';
  if (easeRaw != null) {
    const resolved = canonical(easeRaw);
    if (!(resolved in EASINGS)) {
      // An unknown easing is an ERROR, not a fallback, for `kind:`'s reason in RigFileReader: an
      // easing changes what the file MEANS, and substituting linear would leave the author believing
      // a curve is in force that is not.
      diagnostics.error(where, `'${easeRaw}' is not an easing. Known easings: ${EASING_HELP}.`);
      return null;
    }
    ease = resolved;
  }

  const components = [];
  const named = entries.get('value');
  if (named !== undefined) {
    const value = named.value;
    if (isFiniteNumber(value)) {
      // One number means every axis, which is what `scale: 1.2` obviously means and what
      // `rotate: 0` obviously means.
      for (let axis = 0; axis < shape.axes.length; axis++) {
        components.push(value);
      }
    } else if (Array.isArray(value) && value.length === shape.axes.length
      && value.every(isFiniteNumber)) {
      components.push(...value);
    } else {
      diagnostics.error(where, `'value' must be one finite number or ${shape.axes.length} of them `
        + `(${shape.axes.join(', ')}), got ${JSON.stringify(value)}`);
      return null;
    }
    for (const axis of shape.axes) {
      if (entries.has(axis)) {
        diagnostics.error(where, `names both 'value' and '${axis}'; use one form or the other`);
        return null;
      }
    }
  } else {
    for (const axis of shape.axes) {
      const held = entries.get(axis);
      if (held === undefined) {
        components.push(shape.neutral);
        continue;
      }
      if (!isFiniteNumber(held.value)) {
        diagnostics.error(where, `'${axis}' must be a finite number, got `
          + `${JSON.stringify(held.value)}`);
        return null;
      }
      components.push(held.value);
    }
  }

  if (channel === 'scale' && components.some((component) => component <= 0)) {
    // The renderer clamps a display's scale at zero before sending it, so a zero or negative
    // component is not a small bone — it is a bone that has gone, or a mirrored one. `visible` is
    // the channel for making a bone go away, and it says so.
    diagnostics.error(where, `a scale component is at or below zero (${components.join(', ')}); a `
      + `zero scale makes the bone vanish, which is what the 'visible' channel is for`);
    return null;
  }

  return { t: tick, ease, value: components };
}

/** Reads one keyframe of a stepped channel. The value is the whole keyframe; easing cannot apply. */
function readSteppedKey(raw, channel, where, diagnostics) {
  const entries = canonicalise(raw);
  for (const [key, held] of entries) {
    if (!['t', 'value', 'ease'].includes(key)) {
      diagnostics.warn(where, `unknown keyframe key '${held.authored}'; known keys are t, value`);
    }
  }
  if (entries.has('ease')) {
    diagnostics.warn(where, `declares 'ease' on the stepped channel '${channel}'; a glow, a `
      + `visibility and a tint are renderer state changes the client cannot interpolate, so the `
      + `easing reaches nothing`);
  }

  const tick = entries.get('t')?.value;
  if (!isFiniteNumber(tick) || !Number.isInteger(tick) || tick < 0) {
    diagnostics.error(where, `'t' must be a whole number of ticks at or above zero, got `
      + `${JSON.stringify(tick)}`);
    return null;
  }

  const raw0 = entries.get('value')?.value;
  if (channel === 'tint') {
    const hex = readHex(raw0);
    if (hex === null) {
      diagnostics.error(where, `'value' must be '#rrggbb' or 'none', got ${JSON.stringify(raw0)}`);
      return null;
    }
    return { t: tick, ease: 'step', value: hex };
  }
  if (typeof raw0 !== 'boolean') {
    diagnostics.error(where, `'value' must be true or false, got ${JSON.stringify(raw0)}`);
    return null;
  }
  return { t: tick, ease: 'step', value: raw0 };
}

function readChannel(raw, channel, bone, diagnostics) {
  const where = `track '${bone}', channel '${channel}'`;
  if (!Array.isArray(raw)) {
    diagnostics.error(where, `is not a list of keyframes (got ${typeof raw}). Write it as `
      + `'- { t: 0, ... }' lines.`);
    return null;
  }
  if (raw.length === 0) {
    diagnostics.error(where, 'has no keyframes, so it says nothing. Remove it or give it one.');
    return null;
  }

  const stepped = STEPPED_CHANNELS.includes(channel);
  const keys = [];
  for (let index = 0; index < raw.length; index++) {
    const entry = raw[index];
    if (entry === null || typeof entry !== 'object' || Array.isArray(entry)) {
      diagnostics.error(`${where}, keyframe ${index}`,
        `is not a mapping (got ${JSON.stringify(entry)})`);
      continue;
    }
    const read = stepped
      ? readSteppedKey(entry, channel, `${where}, keyframe ${index}`, diagnostics)
      : readContinuousKey(entry, channel, `${where}, keyframe ${index}`, diagnostics);
    if (read !== null) {
      keys.push(read);
    }
  }
  if (keys.length === 0) {
    return null;
  }

  for (let index = 1; index < keys.length; index++) {
    if (keys[index].t === keys[index - 1].t) {
      diagnostics.error(where, `two keyframes share t=${keys[index].t}; a channel holds one value `
        + `at a time, so the second is unreachable`);
      return null;
    }
    if (keys[index].t < keys[index - 1].t) {
      diagnostics.error(where, `keyframe t=${keys[index].t} comes after t=${keys[index - 1].t} in `
        + `the file but earlier in time; keyframes are read in file order and must ascend`);
      return null;
    }
  }

  return { channel, stepped, keys };
}

function readTrack(bone, raw, diagnostics) {
  const where = `track '${bone}'`;
  if (raw === null || typeof raw !== 'object' || Array.isArray(raw)) {
    diagnostics.error(where, `is not a mapping of channel to keyframes (got `
      + `${JSON.stringify(raw)}). Known channels: ${CHANNELS.join(', ')}.`);
    return null;
  }

  const entries = canonicalise(raw);
  for (const [key, held] of entries) {
    if (!TRACK_KEYS.includes(key)) {
      diagnostics.warn(where, `unknown key '${held.authored}'; known keys are `
        + `blend, ${CHANNELS.join(', ')}`);
    }
  }

  let blend = 'add';
  const blendRaw = entries.get('blend')?.value;
  if (blendRaw != null) {
    const resolved = canonical(blendRaw);
    if (!BLEND_MODES.includes(resolved)) {
      diagnostics.error(where, `'${blendRaw}' is not a blend mode. Known modes: `
        + `${BLEND_MODES.join(', ')}.`);
      return null;
    }
    blend = resolved;
  }

  const channels = [];
  let declared = 0;
  for (const channel of CHANNELS) {
    const held = entries.get(channel);
    if (held === undefined) {
      continue;
    }
    declared++;
    const read = readChannel(held.value, channel, bone, diagnostics);
    if (read !== null) {
      channels.push(read);
    }
  }

  if (channels.length === 0) {
    if (declared === 0) {
      diagnostics.error(where, 'declares no channel, so it moves nothing. Give it a rotate, scale, '
        + 'glow, visible or tint channel, or delete it.');
    }
    // When channels WERE declared and every one of them failed, the per-channel errors above already
    // say why; repeating "declares no channel" at the track would be a second complaint about the
    // first one and would send a reader looking for a missing key that is not missing.
    return null;
  }

  if (blend === 'replace' && !channels.some((entry) => entry.channel === 'rotate')) {
    diagnostics.warn(where, "declares 'blend: replace' but has no rotate channel. The blend mode "
      + 'decides how a rotation combines with the base pose and reaches nothing else: a scale is a '
      + 'multiplier on the bind scale and the stepped channels are not angles at all.');
  }

  return { bone, blend, channels };
}

/**
 * Reads one animation file.
 *
 * @param {string} source the file's text
 * @param {string} fallbackName the name to use when the file declares none
 * @param {object} [options] `{ blendInTicks, blendOutTicks }` defaults standing in for animation.yml
 * @returns {{ animation: object|null, diagnostics: Diagnostics }}
 */
function read(source, fallbackName, options = {}) {
  const diagnostics = new Diagnostics(fallbackName);
  let document;
  try {
    document = parse(source);
  } catch (failure) {
    diagnostics.error(null, failure.message);
    return { animation: null, diagnostics };
  }

  const top = canonicalise(document);
  for (const [key, held] of top) {
    if (!TOP_LEVEL_KEYS.includes(key)) {
      diagnostics.warn(null, `unknown key '${held.authored}'; known keys are name, rig, model, `
        + `duration, loop, priority, blend-in-ticks, blend-out-ticks, tracks`);
    }
  }

  const rig = top.get('rig')?.value;
  if (typeof rig !== 'string' || rig.trim() === '') {
    // Hard: an animation names bones, and a bone name only means something against a rig. There is
    // no default less wrong than refusing — guessing the rig from the file name would bind a boss
    // attack to whatever skeleton happened to share it.
    diagnostics.error(null, "has no 'rig' key, so its bone names name nothing. Add "
      + '`rig: <the rig file this is written against>`.');
  }

  const name = typeof top.get('name')?.value === 'string'
    ? top.get('name').value
    : fallbackName;

  const rawTracks = top.get('tracks')?.value;
  if (rawTracks === null || typeof rawTracks !== 'object' || Array.isArray(rawTracks)) {
    diagnostics.error(null, rawTracks === undefined
      ? "has no 'tracks' section, so it animates nothing."
      : `has a 'tracks' key that is not a mapping of bone name to channels (got `
        + `${JSON.stringify(rawTracks)}).`);
    return { animation: null, diagnostics };
  }

  const tracks = [];
  for (const [bone, raw] of Object.entries(rawTracks)) {
    const read0 = readTrack(bone, raw, diagnostics);
    if (read0 !== null) {
      tracks.push(read0);
    }
  }
  if (tracks.length === 0) {
    diagnostics.error(null, 'has no usable track.');
    return { animation: null, diagnostics };
  }

  let lastKey = 0;
  for (const track of tracks) {
    for (const channel of track.channels) {
      lastKey = Math.max(lastKey, channel.keys[channel.keys.length - 1].t);
    }
  }

  let duration = lastKey;
  const declared = top.get('duration')?.value;
  if (declared !== undefined && declared !== null) {
    if (!Number.isInteger(declared) || declared < 1) {
      diagnostics.error(null, `'duration' must be a whole number of ticks of at least one, got `
        + `${JSON.stringify(declared)}`);
    } else if (declared < lastKey) {
      // Not clamped: a duration shorter than the last keyframe means the file contains motion that
      // can never play, and silently trimming it would leave the author's own last pose unreachable
      // with nothing to point at.
      diagnostics.error(null, `'duration' is ${declared} ticks but the last keyframe is at `
        + `t=${lastKey}. Everything past the duration can never play.`);
    } else {
      duration = declared;
    }
  }
  if (duration < 1) {
    diagnostics.error(null, 'lasts no time at all: every keyframe is at t=0 and no duration is '
      + 'declared. A one-frame animation is a pose; use Model.holdBoneRotation for that.');
  }

  const loop = top.get('loop')?.value === true;
  const priorityRaw = top.get('priority')?.value;
  if (priorityRaw !== undefined && priorityRaw !== null && !Number.isInteger(priorityRaw)) {
    diagnostics.error(null, `'priority' must be a whole number, got `
      + `${JSON.stringify(priorityRaw)}`);
  }
  const priority = Number.isInteger(priorityRaw) ? priorityRaw : 0;

  function ticks(key, fallback) {
    const value = top.get(key)?.value;
    if (value === undefined || value === null) {
      return fallback;
    }
    if (!Number.isInteger(value) || value < 0) {
      diagnostics.error(null, `'${key}' must be a whole number of ticks at or above zero, got `
        + `${JSON.stringify(value)}`);
      return fallback;
    }
    return value;
  }

  // The fallbacks are animation.yml's own declared defaults, and they are NOT the same number: the ramp
  // down is one tick longer because the hand-off is the visible half — a `replace` track fades back to the
  // gait's own LIVE angle, and the gait is moving while it does. This file carried 3 and 3 for a while,
  // which the Java loader's agreement test caught: the specification's § 8 says 3 and 4, and the tool is
  // the half that was wrong.
  const blendInTicks = ticks('blendinticks', options.blendInTicks ?? 3);
  const blendOutTicks = ticks('blendoutticks', options.blendOutTicks ?? 4);

  const animation = {
    name,
    rig: typeof rig === 'string' ? rig : null,
    model: typeof top.get('model')?.value === 'string' ? top.get('model').value : null,
    duration,
    lastKey,
    loop,
    priority,
    blendInTicks,
    blendOutTicks,
    tracks,
  };

  return { animation: diagnostics.hasErrors ? null : animation, diagnostics };
}

// ---------------------------------------------------------------------------------------------
// Checks that need a rate, a rig, or both
// ---------------------------------------------------------------------------------------------

/**
 * The checks that depend on configuration or on the rig, run separately from reading.
 *
 * They are separate because they are not facts about the file: the emission rate is the operator's
 * and the rig is another file, so every one of these has to be re-evaluated on a reload. Reading is
 * a pure function of the text; this is not.
 *
 * @param {object} animation a read animation
 * @param {object} context `{ emissionHz, clientTickHz, rig, animationOwnership }`
 * @param {Diagnostics} diagnostics
 */
function check(animation, context, diagnostics) {
  const emissionHz = context.emissionHz ?? 10;
  const clientTickHz = context.clientTickHz ?? 20;
  // The emission interval, in client ticks. A segment shorter than this is sampled at most once, so
  // it reaches the client as a snap whatever its easing says. Derived, never chosen.
  const interval = clientTickHz / emissionHz;

  for (const track of animation.tracks) {
    const where = `track '${track.bone}'`;

    for (const channel of track.channels) {
      if (channel.stepped) {
        continue;
      }
      for (let index = 1; index < channel.keys.length; index++) {
        const from = channel.keys[index - 1];
        const to = channel.keys[index];
        const span = to.t - from.t;
        if (to.ease !== 'step' && span < interval) {
          diagnostics.warn(`${where}, channel '${channel.channel}'`,
            `the segment from t=${from.t} to t=${to.t} is ${span} tick(s) long, shorter than the `
            + `${interval}-tick emission interval at ${emissionHz} Hz, so it is sampled at most `
            + `once and reaches the client as a snap. Either lengthen it or write 'ease: step', `
            + `which says so.`);
        }
        if (channel.channel === 'rotate') {
          // A bone transform interpolates as a QUATERNION on the client, along the shortest path, so
          // a rotation of more than half a turn between two emissions visibly goes backwards. The
          // angular metric on SO(3) is bi-invariant, so the composed angle is at most the sum of the
          // three per-axis deltas: checking the sum is therefore sufficient, not merely indicative.
          const summed = from.value.reduce(
            (total, component, axis) => total + Math.abs(to.value[axis] - component), 0);
          const perEmission = span === 0 ? summed : (summed / span) * interval;
          if (perEmission >= 180) {
            diagnostics.warn(`${where}, channel 'rotate'`,
              `the segment from t=${from.t} to t=${to.t} turns ${summed.toFixed(1)} degrees, which `
              + `is ${perEmission.toFixed(1)} degrees per ${interval}-tick emission. A bone `
              + `transform interpolates as a quaternion along the shortest path, so anything at or `
              + `above 180 degrees per emission visibly turns the other way.`);
          }
        }
      }
    }

    if (!animation.loop && animation.blendOutTicks === 0) {
      const rotate = track.channels.find((entry) => entry.channel === 'rotate');
      if (rotate !== undefined) {
        const last = rotate.keys[rotate.keys.length - 1];
        if (track.blend === 'replace') {
          diagnostics.warn(where, `is 'blend: replace', does not loop, and has no blend-out. When `
            + `it is retired the bone snaps from its last keyframe back to whatever the gait and `
            + `the physics say. Give it blend-out-ticks, or loop it.`);
        } else if (last.value.some((component) => component !== 0)) {
          diagnostics.warn(where, `ends with the bone ${last.value.map((v) => v.toFixed(1))
            .join('/')} degrees from rest, does not loop, and has no blend-out, so it snaps when `
            + `it is retired. Add a final keyframe at zero, or give it blend-out-ticks.`);
        }
      }
    }
  }

  if (animation.blendInTicks + animation.blendOutTicks > animation.duration) {
    diagnostics.warn(null, `blends in over ${animation.blendInTicks} ticks and out over `
      + `${animation.blendOutTicks}, which is more than its ${animation.duration}-tick duration: the `
      + `two ramps overlap and the animation never reaches full weight, so nothing in it ever plays `
      + `at the amplitude it was authored at.`);
  }

  const rig = context.rig;
  if (rig == null) {
    return;
  }

  if (animation.model !== null && rig.model !== null && animation.model !== rig.model) {
    diagnostics.error(null, `names model '${animation.model}' but rig '${rig.name}' drives `
      + `'${rig.model}'`);
  }

  const ownership = context.animationOwnership ?? 'renderer';
  for (const track of animation.tracks) {
    const where = `track '${track.bone}'`;
    const bone = rig.bones.get(normaliseBone(track.bone));
    if (bone === undefined) {
      // Dropped rather than fatal, which is the rig loader's own rule for a seat naming a bone: a
      // typo in one of twelve tracks must not cost the other eleven. It is reported on every load
      // and every reload, so it cannot decay into silence.
      diagnostics.warn(where, `names a bone rig '${rig.name}' does not declare, so nothing this `
        + `track says can reach the renderer; the track is dropped. The rig declares: `
        + `${[...rig.bones.values()].map((entry) => entry.name).join(', ')}.`);
      continue;
    }
    if (bone.animationOwned && ownership === 'renderer') {
      diagnostics.warn(where, `names a bone the rig marks 'animation-owned', and the policy in `
        + `force is 'renderer', so the bone is never written by this plugin: everything this track `
        + `computes is discarded. Set 'animation-ownership: compose' in the rig, or clear the flag `
        + `on this bone.`);
    }
    const gaitRole = rig.gaitBones.get(normaliseBone(track.bone));
    const rotates = track.channels.some((entry) => entry.channel === 'rotate');
    if (rig.gaitEnabled && gaitRole !== undefined && rotates) {
      // Stated for every such track rather than guessed at, because the tool cannot tell an overlay
      // from a pose and the author can. Both answers are legitimate and the failure of each is
      // silent: an `add` that meant a pose reads as the gait being wrong, and a `replace` that meant
      // an overlay reads as the limb stopping.
      if (track.blend === 'add') {
        diagnostics.warn(where, `rotates '${track.bone}', which the gait drives as `
          + `'${gaitRole}'. With 'blend: add' your angle is an OFFSET from whatever the stride is `
          + `doing — correct for an overlay such as a breath or a flinch, wrong if the pose is `
          + `meant to be the one you drew. Say 'blend: replace' for that.`);
      } else if (animation.loop) {
        diagnostics.warn(where, `is a looping 'blend: replace' on '${track.bone}', which the gait `
          + `drives as '${gaitRole}'. For as long as this plays, that limb stops walking.`);
      }
    }
  }
}

// ---------------------------------------------------------------------------------------------
// Evaluation
// ---------------------------------------------------------------------------------------------

/** Linear interpolation that is exact at both ends. */
function mix(a, b, u) {
  return u <= 0 ? a : u >= 1 ? b : a + (b - a) * u;
}

/**
 * The value of one channel at `phase` ticks into the animation.
 *
 * Before the first keyframe and after the last, the channel HOLDS that keyframe's value. Holding is
 * the only answer that makes a `duration` longer than the last keyframe mean anything — which is how
 * a looping animation gets a tail of stillness without a redundant keyframe — and the only one that
 * does not invent a pose the author never wrote.
 *
 * The easing is read off the keyframe a segment ENDS at, which is how an animator says "ease into
 * this pose" and which makes the first keyframe's easing meaningless rather than ambiguous.
 */
function sample(channel, phase) {
  const keys = channel.keys;
  if (phase <= keys[0].t) {
    return keys[0].value;
  }
  const last = keys[keys.length - 1];
  if (phase >= last.t) {
    return last.value;
  }
  let index = 1;
  while (index < keys.length && keys[index].t <= phase) {
    index++;
  }
  const from = keys[index - 1];
  const to = keys[index];
  if (channel.stepped || to.ease === 'step') {
    return from.value;
  }
  const u = (phase - from.t) / (to.t - from.t);
  const eased = EASINGS[to.ease](u);
  return from.value.map((component, axis) => mix(component, to.value[axis], eased));
}

/**
 * The animation's own weight at `elapsed` ticks, in `[0, 1]`.
 *
 * Blend-in ramps from the instant it was started. Blend-out ramps to the instant it is RETIRED, which
 * is `blendOutTicks` after a stop for a loop or an early stop, and the last `blendOutTicks` of the
 * duration for a one-shot.
 *
 * <h2>Why a one-shot's tail is faded too, which was not the first answer</h2>
 * The first cut applied the blend-out only to an early stop, on the argument that an author's last
 * keyframe IS the ending and fading over it would compress the motion they drew. That is true of an
 * `add` track and FALSE of a `replace` one, and the visualiser is what established it: a `replace`
 * track writes the bone absolutely, so the thing it hands back to on retirement is the base pose —
 * the gait — and the gait is not at zero. A `replace` track ending at exactly zero therefore does not
 * hand back continuously; it hands back to whatever the stride is doing, in one step.
 *
 * <p>Fading the whole contribution toward the base pose over the tail is the only hand-off that is
 * continuous for both modes, and it costs an `add` track nothing: fading a tail that is already at
 * the channel's neutral value leaves it at the neutral value.
 */
function weight(animation, elapsed, stoppedAt) {
  const inWeight = animation.blendInTicks <= 0
    ? 1
    : Math.min(1, Math.max(0, elapsed / animation.blendInTicks));
  if (animation.blendOutTicks <= 0) {
    return stoppedAt != null && elapsed >= stoppedAt ? 0 : inWeight;
  }
  // The instant the weight has to reach zero at.
  const retiredAt = stoppedAt != null
    ? stoppedAt + animation.blendOutTicks
    : (animation.loop ? Infinity : animation.duration);
  if (!Number.isFinite(retiredAt)) {
    return inWeight;
  }
  const out = (retiredAt - elapsed) / animation.blendOutTicks;
  return Math.min(inWeight, Math.min(1, Math.max(0, out)));
}

/** Whether the animation is still in force at `elapsed` ticks — its weight may still be zero. */
function isLive(animation, elapsed, stoppedAt) {
  if (stoppedAt != null) {
    return elapsed <= stoppedAt + animation.blendOutTicks;
  }
  return animation.loop || elapsed <= animation.duration;
}

/** Where a channel is read at `elapsed` ticks: the loop wrap, or the clamp at the end. */
function phaseOf(animation, elapsed) {
  if (!animation.loop) {
    return Math.min(elapsed, animation.duration);
  }
  const wrapped = elapsed % animation.duration;
  return wrapped < 0 ? wrapped + animation.duration : wrapped;
}

/**
 * The whole animation resolved at `elapsed` ticks.
 *
 * The result is deliberately in the shape the engine would write: a per-bone rotation CONTRIBUTION
 * in degrees (what the stage adds to, or writes into, the pose), a per-bone scale MULTIPLIER on the
 * bind scale, and the stepped channels' current values. Nothing here knows what the gait wrote, so a
 * `replace` track reports its contribution as an absolute target plus the flag that says so — which
 * is exactly the information the engine has at the moment the stage runs.
 *
 * @returns {{ elapsed, phase, weight, bones: Map<string, object> }}
 */
function resolve(animation, elapsed, stoppedAt) {
  const phase = phaseOf(animation, elapsed);
  const w = weight(animation, elapsed, stoppedAt);
  const bones = new Map();

  for (const track of animation.tracks) {
    const entry = {
      blend: track.blend,
      rotate: null,
      scale: null,
      glow: null,
      visible: null,
      tint: null,
    };
    for (const channel of track.channels) {
      const value = sample(channel, phase);
      switch (channel.channel) {
        case 'rotate':
          // `add` scales the contribution by the weight; `replace` reports the target and the
          // weight, because the engine mixes it against the base pose the gait wrote and this tool
          // cannot see that pose.
          entry.rotate = track.blend === 'add'
            ? value.map((component) => component * w)
            : value.slice();
          break;
        case 'scale':
          // A scale is a multiplier on the bind scale, so its neutral is one and its blend is a mix
          // toward it. `blend` does not apply: nothing else writes the multiplier.
          entry.scale = value.map((component) => mix(1, component, w));
          break;
        case 'glow':
        case 'visible':
        case 'tint':
          // A stepped channel is a renderer state change and cannot be fractional: a glow is not 30%
          // on. So it is gated on the animation being LIVE rather than on its weight, which means it
          // is in force from the first step — through the blend-in, which has nothing to say about a
          // boolean — and is released when the animation is retired.
          entry[channel.channel] = isLive(animation, elapsed, stoppedAt) ? value : null;
          break;
        default:
          break;
      }
    }
    bones.set(track.bone, entry);
  }

  return { elapsed, phase, weight: w, bones };
}

module.exports = {
  read,
  check,
  resolve,
  sample,
  weight,
  isLive,
  phaseOf,
  canonical,
  normaliseBone,
  CHANNELS,
  CONTINUOUS_CHANNELS,
  STEPPED_CHANNELS,
  CHANNEL_SHAPE,
  EASINGS,
  Diagnostics,
};
