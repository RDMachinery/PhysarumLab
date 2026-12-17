# Physarum Lab

![A Physarum network condensing out of random noise](images/physarum_network.gif)

**An interactive simulation of the slime mould *Physarum polycephalum*, in a single Java file.**

*Physarum* is a single-celled organism with no brain and no nerves, yet it builds efficient networks that link the food sources it finds. It has found the shortest route through a maze and grown a network resembling the Tokyo rail system.

Physarum Lab recreates this behaviour with the agent-based model introduced by Jeff Jones in 2010. Hundreds of thousands of tiny particles follow three local rules, and glowing transport networks emerge from noise.

---

## Quick start

You need **Java 11 or later**. There's no build step and there are no dependencies.

```bash
java PhysarumLab.java
```

A headless speed test is also included:

```bash
java PhysarumLab.java --bench
```

---

## How it works

Each particle repeats three steps on every tick:

1. **Sense.** Sniff the chemical trail at three points ahead: front-left, front and front-right.
2. **Rotate.** Turn towards the strongest scent. If both sides are stronger than the front, pick one at random.
3. **Move and deposit.** Step forward and drop a little chemical where it lands.

After the particles move, the whole trail map **diffuses**, spreading through a 3×3 blur, and **decays**, evaporating slightly.

That's the entire model. Particles follow trails, which makes those trails stronger, which attracts more particles. Weak paths fade and strong ones are reinforced, and a network organises itself with no central control.

---

## Features

- **Live parameters.** Sensor angle, sensor distance, turn angle, step size, random wobble, deposit, decay and diffusion all update while it runs.
- **Up to three species.** Each colony has its own colour and its own trail, and can be set to repel the others so they compete for territory.
- **Food sources.** Click to place nutrients that constantly release chemical. The network grows to connect them.
- **Walls and mazes.** Drag to draw obstacles, right-click to erase, or generate a random maze.
- **Ten presets** (see below).
- **Six palettes:** Slime Mould, Bioluminescent, Neon, Ice, Inferno and Monochrome.
- **Wrap-around or bounded world, and PNG export** of the current frame.
- **Multithreaded** agent and diffusion updates. 200,000 agents run smoothly in real time.

![Three competing species](images/physarum_tribes.gif)

---

## Presets

| Preset | What to look for |
|---|---|
| **Classic Network** | Jones's standard parameters. A web of veins condenses from noise and slowly coarsens. |
| **Fine Mesh** | Short sensors and tight turns give a dense, lace-like mesh. |
| **Thick Veins** | Long sensors and slow decay give a few broad arteries. |
| **Labyrinth** | Wide sensor angle plus a little randomness gives winding, maze-like channels. |
| **Restless Cells** | Turn angle larger than sensor angle. The pattern never settles. |
| **Expanding Ring** | Agents start on a ring facing outwards and spread like a growing colony. |
| **Three Tribes** | Three repelling species carve the world into territories. |
| **Two Rivals** | Two strongly repelling species, with sharp borders between them. |
| **Transport Network** | Sixteen food sources scattered at random. The mould links them into a network, like the Tokyo rail experiment. |
| **Maze Explorer** | A random maze with food in opposite corners. The mould floods and traces the corridors. |

![Transport network linking food sources](images/physarum_transport.png)

---

## Controls

| Control | Effect |
|---|---|
| **Sensor angle** | How far left and right the side sensors point. |
| **Sensor distance** | How far ahead each particle "sniffs". Larger values give coarser networks. |
| **Turn angle** | How sharply a particle turns. Above the sensor angle, patterns become restless. |
| **Step size** | Distance moved per tick. |
| **Wobble** | Chance of a random turn each tick. Adds exploration and organic irregularity. |
| **Deposit** | Chemical dropped per step. |
| **Decay** | Fraction of chemical that evaporates per tick. Higher values give thinner, faster-changing networks. |
| **Diffusion** | How strongly the trail blurs into its neighbours. |
| **Repulsion** | With 2–3 species, how much each one avoids the others' trails. |
| **Food strength / size** | How much chemical each food source emits, and its radius. |
| **Mouse tool** | Add food, draw walls or erase. Right-drag always erases. |
| **World size, agents, species, spawn** | Applied when you press **Reset**. Walls and food are kept across resets. |

---

## A note on mazes

The real *Physarum* solves mazes because tubes carrying more flow thicken while idle tubes wither. That's a hydraulic feedback captured by the Tero model, not by Jones's particle model. In Physarum Lab the mould floods the maze and traces its corridors beautifully, but it doesn't reliably shrink back to the single shortest path. Hence the name **Maze Explorer**. Adding flow-based tube adaptation would make a good future experiment.

![The mould exploring a maze](images/physarum_maze.png)

---

## Background reading

- T. Nakagaki, H. Yamada & Á. Tóth, *Maze-solving by an amoeboid organism*, **Nature** 407, 470 (2000).
- A. Tero et al., *Rules for biologically inspired adaptive network design*, **Science** 327, 439–442 (2010).
- J. Jones, *Characteristics of pattern formation and evolution in approximations of Physarum transport networks*, **Artificial Life** 16(2), 127–153 (2010).

---

## Part of a series

Physarum Lab joins a collection of single-file artificial-life experiments, including Tierra Lab, Lenia Lab, Flow Lenia Lab, Particle Life Lab, Primordial Soup Lab and Gray–Scott Lab.

## Licence

MIT. Free to use, modify and share.

**Author:** Mario Gianota, with Claude
