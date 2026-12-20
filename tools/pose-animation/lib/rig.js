'use strict';

/**
 * Just enough of the rig format to answer the three questions an animation file raises about it.
 *
 * 1. Does this bone exist? (a track on a bone the rig does not declare reaches nothing)
 * 2. Is it `animation-owned`? (under the default policy, nothing this plugin writes reaches it)
 * 3. Does the gait drive it? (an `add` rotation there is an offset from a stride, not a pose)
 *
 * …and one more that is not a question about correctness but about cost: how many bones does a track
 * actually dirty. Dirty tracking propagates DOWN the hierarchy, because a parent turning changes a
 * child's absolute transform even though the child's own angles did not — so animating one bone
 * re-emits its whole rig subtree, and that product is the number an author should see before they
 * animate a root.
 *
 * It reads the real `rigs/*.yml` files. It is not a validator for them: `RigLoader` is, and it says
 * far more. Anything this cannot make sense of is reported and skipped.
 */

const { parse } = require('./yaml');
const { canonical, normaliseBone } = require('./animation');

/**
 * Reads a rig file.
 *
 * @param {string} source the file's text
 * @param {string} fallbackName the name to use when the file declares none
 * @returns {{ rig: object|null, problems: string[] }}
 */
function readRig(source, fallbackName) {
  const problems = [];
  let document;
  try {
    document = parse(source);
  } catch (failure) {
    return { rig: null, problems: [failure.message] };
  }

  const pick = (key) => {
    for (const [authored, value] of Object.entries(document)) {
      if (canonical(authored) === key) {
        return value;
      }
    }
    return undefined;
  };

  const rawBones = pick('bones');
  if (rawBones === null || typeof rawBones !== 'object' || Array.isArray(rawBones)) {
    return { rig: null, problems: ["has no readable 'bones' section"] };
  }

  const bones = new Map();
  const order = [];
  for (const [authored, raw] of Object.entries(rawBones)) {
    const key = normaliseBone(authored);
    const options = (raw === null || typeof raw !== 'object' || Array.isArray(raw)) ? {} : raw;
    let parent = null;
    let animationOwned = false;
    let hasPhysics = false;
    for (const [optionKey, optionValue] of Object.entries(options)) {
      switch (canonical(optionKey)) {
        case 'parent':
          parent = typeof optionValue === 'string' ? normaliseBone(optionValue) : null;
          break;
        case 'animationowned':
          animationOwned = optionValue === true;
          break;
        case 'physics':
          hasPhysics = optionValue !== null && typeof optionValue === 'object';
          break;
        default:
          break;
      }
    }
    bones.set(key, { name: authored, key, parent, animationOwned, hasPhysics });
    order.push(key);
  }

  for (const bone of bones.values()) {
    if (bone.parent !== null && !bones.has(bone.parent)) {
      problems.push(`bone '${bone.name}' names parent '${bone.parent}', which the rig does not `
        + 'declare');
      bone.parent = null;
    }
  }

  const gait = pick('gait');
  let gaitEnabled = true;
  const gaitBones = new Map();
  if (gait !== undefined && gait !== null && typeof gait === 'object' && !Array.isArray(gait)) {
    for (const [key, value] of Object.entries(gait)) {
      if (canonical(key) === 'enabled') {
        gaitEnabled = value !== false;
      }
      if (canonical(key) === 'roles' && value !== null && typeof value === 'object') {
        for (const [role, bone] of Object.entries(value)) {
          if (typeof bone === 'string') {
            gaitBones.set(normaliseBone(bone), role);
          }
        }
      }
    }
  }
  // A rig that declares no roles at all is driven by the CONVENTIONAL limb names, which this tool
  // does not reproduce: reproducing it would mean carrying a copy of the convention that could drift
  // from the engine's silently. So the gait-bone set is only populated from an explicit role table,
  // and a rig with a gait but no roles gets the honest answer "unknown" rather than a guess.
  const gaitRolesDeclared = gaitBones.size > 0;

  const ownershipRaw = pick('animationownership');
  const animationOwnership = typeof ownershipRaw === 'string'
    ? canonical(ownershipRaw)
    : null;

  return {
    rig: {
      name: typeof pick('name') === 'string' ? pick('name') : fallbackName,
      model: typeof pick('model') === 'string' ? pick('model') : null,
      kind: typeof pick('kind') === 'string' ? canonical(pick('kind')) : 'creature',
      bones,
      order,
      gaitEnabled,
      gaitBones,
      gaitRolesDeclared,
      animationOwnership,
    },
    problems,
  };
}

/**
 * Every bone at or below `roots` in the rig hierarchy.
 *
 * This is the emission cost of moving `roots`: the dirty tracker admits a bone when its own angles
 * move OR any rig ancestor was admitted, so the packet count is the size of this set and not the size
 * of `roots`.
 */
function subtreeOf(rig, roots) {
  const dirty = new Set();
  for (const root of roots) {
    const key = normaliseBone(root);
    if (rig.bones.has(key)) {
      dirty.add(key);
    }
  }
  // One ascending pass is enough only if the file is topological, which a rig file is required to be
  // but this reader does not enforce; so iterate to a fixed point instead, which is cheap at this
  // size and cannot depend on declaration order.
  for (;;) {
    let grew = false;
    for (const bone of rig.bones.values()) {
      if (!dirty.has(bone.key) && bone.parent !== null && dirty.has(bone.parent)) {
        dirty.add(bone.key);
        grew = true;
      }
    }
    if (!grew) {
      return dirty;
    }
  }
}

module.exports = { readRig, subtreeOf };
