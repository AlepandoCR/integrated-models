'use strict';

/**
 * A canonical, line-oriented rendering of a read animation.
 *
 * It exists for exactly one reason: `docs/pose-animations.md` § 12 makes the exit criterion of the Java
 * loader's phase that **it and this tool agree, keyframe for keyframe, on both example files** — and an
 * agreement nobody can run is a claim rather than a test. So this emits a text the Java side emits too,
 * byte for byte, and the committed output of this function is the fixture `PoseAnimationToolAgreementTest`
 * asserts against. A disagreement means one of the two is wrong, which is the whole point of the tool
 * being the specification's executable half.
 *
 * Three properties make the comparison trustworthy rather than merely convenient:
 *
 * 1. **Only READ state appears.** No evaluated sample, no weight, no diagnostic prose. Those are where the
 *    two implementations are allowed to differ in wording, and where a float would have to survive two
 *    different arithmetics to compare equal.
 * 2. **The order is canonical.** Tracks in file order, channels in the format's own channel order, never in
 *    the order the file happened to write them.
 * 3. **Floats are printed to a fixed six decimals**, which every authored value in this format reaches
 *    exactly: a keyframe value is a literal the author typed or a neutral fill, so nothing arrives here
 *    having been computed. `-0` is normalised to `0`, because Java prints the sign and JavaScript does not.
 */

const { CHANNELS, CHANNEL_SHAPE, STEPPED_CHANNELS } = require('./animation');

/** Decimal places every float in the dump is printed to; see the header. */
const DECIMALS = 6;

function number(value) {
  // -0 would print as "-0.000000" from Java's formatter and "0.000000" from toFixed, so it is normalised
  // on both sides rather than left to differ on a value no author writes deliberately.
  return (value === 0 ? 0 : value).toFixed(DECIMALS);
}

/** How many renderer state changes one track asks for; mirrors PoseTrack.steppedTransitionCount(). */
function steppedTransitionCount(track) {
  let transitions = 0;
  for (const channel of track.channels) {
    if (!STEPPED_CHANNELS.includes(channel.channel)) {
      continue;
    }
    // The first keyframe is always a statement, because a stepped channel takes force when the animation
    // becomes live and the stage has to assert it; a keyframe repeating the previous value is free.
    transitions++;
    for (let index = 1; index < channel.keys.length; index++) {
      if (channel.keys[index].value !== channel.keys[index - 1].value) {
        transitions++;
      }
    }
  }
  return transitions;
}

/** The easing spelling, from the canonical form the reader stores. */
function easing(key) {
  switch (key) {
    case 'easein': return 'ease-in';
    case 'easeout': return 'ease-out';
    case 'easeinout': return 'ease-in-out';
    default: return key;
  }
}

/**
 * The animation as canonical text.
 *
 * @param {object} animation a read animation, as `animation.read` returns it
 * @returns {string} the dump, newline-terminated
 */
function dump(animation) {
  const lines = [];
  let transitions = 0;
  for (const track of animation.tracks) {
    transitions += steppedTransitionCount(track);
  }

  lines.push(`animation ${animation.name}`);
  lines.push(`rig ${animation.rig}`);
  lines.push(`model ${animation.model === null ? '-' : animation.model}`);
  lines.push(`duration ${animation.duration}`);
  lines.push(`last-keyframe ${animation.lastKey}`);
  lines.push(`loop ${animation.loop}`);
  lines.push(`priority ${animation.priority}`);
  lines.push(`blend-in ${animation.blendInTicks}`);
  lines.push(`blend-out ${animation.blendOutTicks}`);
  lines.push(`transitions ${transitions}`);
  lines.push(`tracks ${animation.tracks.length}`);

  for (const track of animation.tracks) {
    const ordered = CHANNELS
      .map((name) => track.channels.find((entry) => entry.channel === name))
      .filter((entry) => entry !== undefined);
    lines.push(`  track ${track.bone} blend=${track.blend} channels=${ordered.length}`);
    for (const channel of ordered) {
      const kind = channel.stepped ? 'stepped' : 'continuous';
      lines.push(`    channel ${channel.channel} ${kind} keyframes=${channel.keys.length}`);
      for (const key of channel.keys) {
        if (channel.stepped) {
          lines.push(`      key t=${key.t} value=${key.value}`);
        } else {
          const shape = CHANNEL_SHAPE[channel.channel];
          const value = key.value.slice(0, shape.axes.length).map(number).join(',');
          lines.push(`      key t=${key.t} ease=${easing(key.ease)} value=${value}`);
        }
      }
    }
  }

  return `${lines.join('\n')}\n`;
}

module.exports = { dump, steppedTransitionCount };
