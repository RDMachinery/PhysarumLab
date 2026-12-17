import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.File;
import java.util.*;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

/**
 * Physarum Lab
 * ------------
 * An interactive simulation of the slime mould Physarum polycephalum, using the
 * agent-based model introduced by Jeff Jones (2010).
 *
 * Hundreds of thousands of tiny "particles" each follow three simple rules:
 *   1. SENSE  - sniff the chemical trail at three points ahead (left, front, right)
 *   2. ROTATE - turn towards the strongest smell
 *   3. MOVE   - step forward and deposit a little more chemical
 * The trail map then diffuses and decays. From nothing more than this, glowing,
 * self-organising transport networks emerge - much like the real organism, which
 * famously solved mazes (Nakagaki et al., 2000) and rebuilt a network resembling
 * the Tokyo rail system (Tero et al., 2010).
 *
 * Features: up to three competing species, food sources, drawable walls/mazes,
 * live parameter sliders, presets, several colour palettes, and PNG export.
 *
 * Run:   java PhysarumLab.java
 * Bench: java PhysarumLab.java --bench      (headless speed test)
 *
 * Author: Mario Gianota, with Claude
 * Licence: MIT
 */
public class PhysarumLab extends JFrame {

    // =====================================================================
    //  Parameters (changed live by the sliders)
    // =====================================================================
    static final class Params {
        volatile float sensorAngle = (float) Math.toRadians(22.5);
        volatile float sensorDist = 9f;
        volatile float turnAngle = (float) Math.toRadians(45);
        volatile float stepSize = 1f;
        volatile float deposit = 5f;
        volatile float decay = 0.10f;
        volatile float diffusion = 1f;
        volatile float repulsion = 1f;
        volatile float jitter = 0f;
        volatile float foodStrength = 10f;
        volatile float gain = 0.03f;
        volatile int stepsPerFrame = 1;
        volatile boolean wrap = true;
        volatile int palette = 0;
    }

    // =====================================================================
    //  Fast trigonometry
    // =====================================================================
    static final float TWO_PI = (float) (Math.PI * 2);
    static final int TRIG = 8192;
    static final float[] SIN = new float[TRIG], COS = new float[TRIG];
    static {
        for (int i = 0; i < TRIG; i++) {
            double a = i * 2 * Math.PI / TRIG;
            SIN[i] = (float) Math.sin(a);
            COS[i] = (float) Math.cos(a);
        }
    }
    static int ti(float a) { return ((int) (a * (TRIG / TWO_PI))) & (TRIG - 1); }

    // =====================================================================
    //  The simulation
    // =====================================================================
    static final class Sim {
        final int W, H, N, species, agents;
        final float[][] trail, tmp;
        final boolean[] wall;
        final float[] ax, ay, ah;
        final byte[] as;
        final List<int[]> food = new CopyOnWriteArrayList<>();   // {x, y, radius}
        long steps;
        final int chunks = Math.max(4, Runtime.getRuntime().availableProcessors() * 4);

        Sim(int W, int H, int species, int agents) {
            this.W = W; this.H = H; this.N = W * H;
            this.species = species; this.agents = agents;
            trail = new float[3][N];
            tmp = new float[3][N];
            wall = new boolean[N];
            ax = new float[agents]; ay = new float[agents]; ah = new float[agents];
            as = new byte[agents];
        }

        void spawn(String pattern, Random rnd) {
            float cx = W / 2f, cy = H / 2f, m = Math.min(W, H);
            for (int i = 0; i < agents; i++) {
                as[i] = (byte) (i % species);
                float x, y, h;
                int tries = 0;
                do {
                    switch (pattern) {
                        case "Centre disc": {
                            float r = (float) Math.sqrt(rnd.nextFloat()) * m * 0.15f;
                            float a = rnd.nextFloat() * TWO_PI;
                            x = cx + (float) Math.cos(a) * r; y = cy + (float) Math.sin(a) * r;
                            h = rnd.nextFloat() * TWO_PI;
                            break;
                        }
                        case "Ring (inward)":
                        case "Ring (outward)": {
                            float a = rnd.nextFloat() * TWO_PI;
                            float r = m * 0.35f + (rnd.nextFloat() - 0.5f) * 4;
                            x = cx + (float) Math.cos(a) * r; y = cy + (float) Math.sin(a) * r;
                            h = pattern.endsWith("(inward)") ? a + (float) Math.PI : a;
                            break;
                        }
                        case "Species sectors": {
                            float base = TWO_PI * as[i] / species;
                            float a = base + rnd.nextFloat() * TWO_PI / species;
                            float r = (float) Math.sqrt(rnd.nextFloat()) * m * 0.45f;
                            x = cx + (float) Math.cos(a) * r; y = cy + (float) Math.sin(a) * r;
                            h = rnd.nextFloat() * TWO_PI;
                            break;
                        }
                        case "Food nodes": {
                            if (!food.isEmpty()) {
                                int[] f = food.get(rnd.nextInt(food.size()));
                                float a = rnd.nextFloat() * TWO_PI;
                                float r = rnd.nextFloat() * (f[2] + 3);
                                x = f[0] + (float) Math.cos(a) * r; y = f[1] + (float) Math.sin(a) * r;
                                h = rnd.nextFloat() * TWO_PI;
                                break;
                            }
                            // fall through to random if there is no food
                        }
                        default:
                            x = rnd.nextFloat() * W; y = rnd.nextFloat() * H;
                            h = rnd.nextFloat() * TWO_PI;
                    }
                    x = Math.max(0, Math.min(W - 0.01f, x));
                    y = Math.max(0, Math.min(H - 0.01f, y));
                    tries++;
                } while (wall[(int) y * W + (int) x] && tries < 50);
                h %= TWO_PI; if (h < 0) h += TWO_PI;
                ax[i] = x; ay[i] = y; ah[i] = h;
            }
        }

        private float sense(float x, float y, float a, float d, int s, float rep, boolean wrap) {
            int t = ti(a);
            int sx = (int) (x + COS[t] * d), sy = (int) (y + SIN[t] * d);
            if (wrap) {
                sx %= W; if (sx < 0) sx += W;
                sy %= H; if (sy < 0) sy += H;
            } else if (sx < 0 || sy < 0 || sx >= W || sy >= H) {
                return -1e9f;
            }
            int idx = sy * W + sx;
            if (wall[idx]) return -1e9f;
            float v = trail[s][idx];
            if (species > 1) {
                for (int o = 0; o < species; o++) if (o != s) v -= rep * trail[o][idx];
            }
            return v;
        }

        void step(Params p) {
            final float SA = p.sensorAngle, SO = p.sensorDist, RA = p.turnAngle, SS = p.stepSize;
            final float DEP = p.deposit, REP = p.repulsion, JIT = p.jitter;
            final boolean wrap = p.wrap;

            // ---- 1. agents: sense, rotate, move, deposit ----
            IntStream.range(0, chunks).parallel().forEach(c -> {
                ThreadLocalRandom r = ThreadLocalRandom.current();
                int from = (int) ((long) agents * c / chunks);
                int to = (int) ((long) agents * (c + 1) / chunks);
                for (int i = from; i < to; i++) {
                    float x = ax[i], y = ay[i], h = ah[i];
                    int s = as[i];
                    float f = sense(x, y, h, SO, s, REP, wrap);
                    float fl = sense(x, y, h + SA, SO, s, REP, wrap);
                    float fr = sense(x, y, h - SA, SO, s, REP, wrap);

                    if (f > fl && f > fr) {
                        // keep going straight
                    } else if (f < fl && f < fr) {
                        h += r.nextBoolean() ? RA : -RA;
                    } else if (fl > fr) {
                        h += RA;
                    } else if (fr > fl) {
                        h -= RA;
                    }
                    if (JIT > 0 && r.nextFloat() < JIT) h += (r.nextFloat() - 0.5f) * 2 * RA;

                    int t = ti(h);
                    float nx = x + COS[t] * SS, ny = y + SIN[t] * SS;
                    boolean blocked;
                    if (wrap) {
                        if (nx < 0) nx += W; else if (nx >= W) nx -= W;
                        if (ny < 0) ny += H; else if (ny >= H) ny -= H;
                        if (nx < 0 || nx >= W) nx = 0;
                        if (ny < 0 || ny >= H) ny = 0;
                        blocked = false;
                    } else {
                        blocked = nx < 0 || ny < 0 || nx >= W || ny >= H;
                    }
                    if (!blocked) {
                        int idx = (int) ny * W + (int) nx;
                        if (wall[idx]) blocked = true;
                        else {
                            x = nx; y = ny;
                            trail[s][idx] += DEP;
                        }
                    }
                    if (blocked) h = r.nextFloat() * TWO_PI;
                    if (h < 0) h += TWO_PI; else if (h >= TWO_PI) h -= TWO_PI;
                    ax[i] = x; ay[i] = y; ah[i] = h;
                }
            });

            // ---- 2. food sources pump chemical into every species' trail ----
            final float FS = p.foodStrength;
            if (FS > 0) {
                for (int[] f : food) {
                    int fx = f[0], fy = f[1], rr = f[2];
                    for (int dy = -rr; dy <= rr; dy++) {
                        for (int dx = -rr; dx <= rr; dx++) {
                            if (dx * dx + dy * dy > rr * rr) continue;
                            int px = fx + dx, py = fy + dy;
                            if (px < 0 || py < 0 || px >= W || py >= H) continue;
                            int idx = py * W + px;
                            for (int s = 0; s < species; s++) trail[s][idx] += FS;
                        }
                    }
                }
            }

            // ---- 3. diffuse (3x3 mean) and decay ----
            final float decayMul = 1f - p.decay, dw = p.diffusion;
            for (int s = 0; s < species; s++) {
                final float[] src = trail[s], dst = tmp[s];
                IntStream.range(0, H).parallel().forEach(y -> {
                    int ym = (y == 0) ? (wrap ? H - 1 : 0) : y - 1;
                    int yp = (y == H - 1) ? (wrap ? 0 : H - 1) : y + 1;
                    int rm = ym * W, r0 = y * W, rp = yp * W;
                    for (int x = 0; x < W; x++) {
                        int xm = (x == 0) ? (wrap ? W - 1 : 0) : x - 1;
                        int xp = (x == W - 1) ? (wrap ? 0 : W - 1) : x + 1;
                        float sum = src[rm + xm] + src[rm + x] + src[rm + xp]
                                  + src[r0 + xm] + src[r0 + x] + src[r0 + xp]
                                  + src[rp + xm] + src[rp + x] + src[rp + xp];
                        float c = src[r0 + x];
                        float v = (c + (sum / 9f - c) * dw) * decayMul;
                        dst[r0 + x] = wall[r0 + x] ? 0f : v;
                    }
                });
                trail[s] = dst;
                tmp[s] = src;
            }
            steps++;
        }

        void clearTrails() {
            for (int s = 0; s < 3; s++) Arrays.fill(trail[s], 0f);
        }

        void paintWall(int cx, int cy, int r, boolean on) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dx = -r; dx <= r; dx++) {
                    if (dx * dx + dy * dy > r * r) continue;
                    int x = cx + dx, y = cy + dy;
                    if (x < 0 || y < 0 || x >= W || y >= H) continue;
                    wall[y * W + x] = on;
                }
            }
        }
    }

    // =====================================================================
    //  Colour
    // =====================================================================
    static final String[] PALETTE_NAMES = {
            "Slime Mould", "Bioluminescent", "Neon", "Ice", "Inferno", "Monochrome"
    };
    static final int[][][] PALETTE_STOPS = {
            {{0, 0, 0}, {45, 30, 0}, {170, 110, 10}, {245, 190, 40}, {255, 250, 205}},
            {{0, 0, 0}, {0, 35, 30}, {0, 140, 100}, {40, 230, 160}, {225, 255, 240}},
            {{0, 0, 0}, {50, 0, 80}, {200, 0, 160}, {255, 90, 220}, {190, 255, 255}},
            {{0, 0, 0}, {0, 15, 55}, {0, 110, 200}, {60, 210, 255}, {245, 255, 255}},
            {{0, 0, 0}, {70, 10, 80}, {190, 40, 60}, {245, 130, 20}, {252, 250, 165}},
            {{0, 0, 0}, {60, 60, 60}, {140, 140, 140}, {210, 210, 210}, {255, 255, 255}},
    };
    static final int[][] SPECIES_RGB = {{255, 170, 30}, {40, 200, 255}, {255, 60, 170}};
    static final int WALL_RGB = 0x3a3f4a;

    static int[][] buildLuts() {
        int[][] luts = new int[PALETTE_STOPS.length][256];
        for (int p = 0; p < PALETTE_STOPS.length; p++) {
            int[][] st = PALETTE_STOPS[p];
            int seg = st.length - 1;
            for (int i = 0; i < 256; i++) {
                float t = i / 255f * seg;
                int k = Math.min(seg - 1, (int) t);
                float f = t - k;
                int r = (int) (st[k][0] + (st[k + 1][0] - st[k][0]) * f);
                int g = (int) (st[k][1] + (st[k + 1][1] - st[k][1]) * f);
                int b = (int) (st[k][2] + (st[k + 1][2] - st[k][2]) * f);
                luts[p][i] = (r << 16) | (g << 8) | b;
            }
        }
        return luts;
    }

    // 1 - exp(-x) for x in [0, 8), 1024 entries, mapped to 0..255
    static final int[] TONE = new int[1024];
    static {
        for (int i = 0; i < 1024; i++) TONE[i] = (int) Math.round(255 * (1 - Math.exp(-i / 128.0)));
    }
    static int tone(float v, float gain) {
        float g = v * gain;
        if (g <= 0) return 0;
        if (g >= 8) return 255;
        return TONE[(int) (g * 128)];
    }

    static void render(Sim sim, Params p, int[][] luts, int[] px) {
        final int W = sim.W, H = sim.H, S = sim.species;
        final float gain = p.gain;
        final int[] lut = luts[p.palette];
        IntStream.range(0, H).parallel().forEach(y -> {
            int row = y * W;
            for (int x = 0; x < W; x++) {
                int idx = row + x;
                if (sim.wall[idx]) { px[idx] = WALL_RGB; continue; }
                if (S == 1) {
                    px[idx] = lut[tone(sim.trail[0][idx], gain)];
                } else {
                    int r = 0, g = 0, b = 0;
                    for (int s = 0; s < S; s++) {
                        int t = tone(sim.trail[s][idx], gain);
                        r += SPECIES_RGB[s][0] * t;
                        g += SPECIES_RGB[s][1] * t;
                        b += SPECIES_RGB[s][2] * t;
                    }
                    r = Math.min(255, r / 255); g = Math.min(255, g / 255); b = Math.min(255, b / 255);
                    px[idx] = (r << 16) | (g << 8) | b;
                }
            }
        });
    }

    // =====================================================================
    //  Application state
    // =====================================================================
    final Params params = new Params();
    final int[][] luts = buildLuts();
    final Object lock = new Object();
    volatile Sim sim;
    volatile BufferedImage front, back;
    volatile boolean running = true, stepOnce = false;
    volatile double fps = 0;

    // settings applied on reset
    int gridSize = 600, agentCount = 200_000, speciesCount = 1;
    String spawnPattern = "Random";

    final Map<String, JSlider> sliders = new HashMap<>();
    JComboBox<String> gridBox, agentBox, speciesBox, spawnBox, paletteBox, toolBox;
    JCheckBox wrapBox;
    JButton playBtn;
    JLabel status;
    Canvas canvas;
    int brush = 5, foodRadius = 5;

    static final String[] GRID_OPTS = {"400 × 400", "600 × 600", "800 × 800", "1000 × 1000"};
    static final int[] GRID_VALS = {400, 600, 800, 1000};
    static final String[] AGENT_OPTS = {"25,000", "50,000", "100,000", "200,000", "400,000", "800,000"};
    static final int[] AGENT_VALS = {25_000, 50_000, 100_000, 200_000, 400_000, 800_000};
    static final String[] SPAWN_OPTS = {"Random", "Centre disc", "Ring (inward)", "Ring (outward)",
            "Species sectors", "Food nodes"};
    static final String[] TOOL_OPTS = {"Add food", "Draw wall", "Erase"};
    static final String[] PRESETS = {"Classic Network", "Fine Mesh", "Thick Veins", "Labyrinth",
            "Restless Cells", "Expanding Ring", "Three Tribes", "Two Rivals", "Transport Network", "Maze Explorer"};

    // =====================================================================
    //  Construction
    // =====================================================================
    public PhysarumLab() {
        super("Physarum Lab — slime mould transport networks");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setLayout(new BorderLayout());

        canvas = new Canvas();
        add(canvas, BorderLayout.CENTER);

        JPanel controls = buildControls();
        JScrollPane scroll = new JScrollPane(controls,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setPreferredSize(new Dimension(320, 800));
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, BorderLayout.EAST);

        status = new JLabel(" ");
        status.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        add(status, BorderLayout.SOUTH);

        setSize(1300, 880);
        setLocationRelativeTo(null);

        reset(true);
        Thread t = new Thread(this::loop, "physarum-sim");
        t.setDaemon(true);
        t.start();
    }

    // =====================================================================
    //  Controls
    // =====================================================================
    JPanel buildControls() {
        JPanel root = new JPanel();
        root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));
        root.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        // ---- Run ----
        JPanel run = section("Run");
        playBtn = new JButton("Pause");
        playBtn.addActionListener(e -> { running = !running; playBtn.setText(running ? "Pause" : "Play"); });
        JButton stepBtn = new JButton("Step");
        stepBtn.addActionListener(e -> stepOnce = true);
        JButton resetBtn = new JButton("Reset");
        resetBtn.addActionListener(e -> reset(false));
        run.add(row(playBtn, stepBtn, resetBtn));
        JButton clearTrail = new JButton("Clear trails");
        clearTrail.addActionListener(e -> { synchronized (lock) { sim.clearTrails(); } });
        JButton save = new JButton("Save PNG…");
        save.addActionListener(e -> savePng());
        run.add(row(clearTrail, save));
        JComboBox<String> presetBox = new JComboBox<>(PRESETS);
        JButton applyPreset = new JButton("Load");
        applyPreset.addActionListener(e -> applyPreset((String) presetBox.getSelectedItem()));
        run.add(row(new JLabel("Preset:"), presetBox, applyPreset));
        addSlider(run, "Steps per frame", 1, 10, 1, v -> String.valueOf(v), v -> params.stepsPerFrame = v);
        root.add(run);

        // ---- Population ----
        JPanel pop = section("Population (applied on Reset)");
        gridBox = new JComboBox<>(GRID_OPTS); gridBox.setSelectedIndex(1);
        agentBox = new JComboBox<>(AGENT_OPTS); agentBox.setSelectedIndex(3);
        speciesBox = new JComboBox<>(new String[]{"1", "2", "3"});
        spawnBox = new JComboBox<>(SPAWN_OPTS);
        pop.add(labelled("World size", gridBox));
        pop.add(labelled("Agents", agentBox));
        pop.add(labelled("Species", speciesBox));
        pop.add(labelled("Spawn", spawnBox));
        root.add(pop);

        // ---- Sensing & motion ----
        JPanel sm = section("Sensing & Motion");
        addSlider(sm, "Sensor angle", 10, 900, 225, v -> String.format("%.1f°", v / 10f),
                v -> params.sensorAngle = (float) Math.toRadians(v / 10.0));
        addSlider(sm, "Sensor distance", 1, 40, 9, v -> v + " px", v -> params.sensorDist = v);
        addSlider(sm, "Turn angle", 10, 900, 450, v -> String.format("%.1f°", v / 10f),
                v -> params.turnAngle = (float) Math.toRadians(v / 10.0));
        addSlider(sm, "Step size", 2, 40, 10, v -> String.format("%.1f px", v / 10f),
                v -> params.stepSize = v / 10f);
        addSlider(sm, "Wobble (random turns)", 0, 50, 0, v -> v + "%", v -> params.jitter = v / 100f);
        root.add(sm);

        // ---- Chemistry ----
        JPanel ch = section("Trail Chemistry");
        addSlider(ch, "Deposit", 1, 200, 50, v -> String.format("%.1f", v / 10f), v -> params.deposit = v / 10f);
        addSlider(ch, "Decay", 1, 500, 100, v -> String.format("%.3f", v / 1000f), v -> params.decay = v / 1000f);
        addSlider(ch, "Diffusion", 0, 100, 100, v -> v + "%", v -> params.diffusion = v / 100f);
        addSlider(ch, "Repulsion between species", 0, 300, 100, v -> String.format("%.2f", v / 100f),
                v -> params.repulsion = v / 100f);
        wrapBox = new JCheckBox("Wrap edges (torus world)", true);
        wrapBox.addActionListener(e -> params.wrap = wrapBox.isSelected());
        ch.add(left(wrapBox));
        root.add(ch);

        // ---- Food & walls ----
        JPanel fw = section("Food & Walls (click / drag on the world)");
        toolBox = new JComboBox<>(TOOL_OPTS);
        fw.add(labelled("Mouse tool", toolBox));
        addSlider(fw, "Food strength", 0, 50, 10, v -> String.valueOf(v), v -> params.foodStrength = v);
        addSlider(fw, "Food size", 1, 15, 5, v -> v + " px", v -> foodRadius = v);
        addSlider(fw, "Brush size", 1, 20, 5, v -> v + " px", v -> brush = v);
        JButton clrFood = new JButton("Clear food");
        clrFood.addActionListener(e -> sim.food.clear());
        JButton clrWall = new JButton("Clear walls");
        clrWall.addActionListener(e -> { synchronized (lock) { Arrays.fill(sim.wall, false); } });
        JButton rndFood = new JButton("Scatter food");
        rndFood.addActionListener(e -> scatterFood(14));
        fw.add(row(rndFood, clrFood));
        fw.add(row(clrWall));
        root.add(fw);

        // ---- Display ----
        JPanel dp = section("Display");
        paletteBox = new JComboBox<>(PALETTE_NAMES);
        paletteBox.addActionListener(e -> params.palette = paletteBox.getSelectedIndex());
        dp.add(labelled("Palette", paletteBox));
        addSlider(dp, "Brightness", 1, 300, 30, v -> String.format("%.3f", v / 1000f), v -> params.gain = v / 1000f);
        JLabel note = new JLabel("<html><i>With 2–3 species each one has its own colour.</i></html>");
        dp.add(left(note));
        root.add(dp);

        // ---- About ----
        JButton about = new JButton("About Physarum…");
        about.addActionListener(e -> showAbout());
        root.add(row(about));
        root.add(Box.createVerticalGlue());
        return root;
    }

    JPanel section(String title) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(BorderFactory.createTitledBorder(BorderFactory.createEtchedBorder(), title,
                TitledBorder.LEFT, TitledBorder.TOP));
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    JPanel row(JComponent... cs) {
        JPanel r = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        for (JComponent c : cs) r.add(c);
        r.setAlignmentX(Component.LEFT_ALIGNMENT);
        r.setMaximumSize(new Dimension(Integer.MAX_VALUE, r.getPreferredSize().height));
        return r;
    }

    JPanel labelled(String label, JComponent c) {
        JLabel l = new JLabel(label);
        l.setPreferredSize(new Dimension(90, l.getPreferredSize().height));
        return row(l, c);
    }

    JPanel left(JComponent c) { return row(c); }

    void addSlider(JPanel panel, String name, int min, int max, int val, IntFunction<String> fmt, IntConsumer apply) {
        JLabel l = new JLabel(name + ": " + fmt.apply(val));
        JSlider s = new JSlider(min, max, val);
        s.setPreferredSize(new Dimension(270, 22));
        s.addChangeListener(e -> { l.setText(name + ": " + fmt.apply(s.getValue())); apply.accept(s.getValue()); });
        apply.accept(val);
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel lr = row(l);
        JPanel sr = row(s);
        box.add(lr);
        box.add(sr);
        box.setMaximumSize(new Dimension(Integer.MAX_VALUE, box.getPreferredSize().height));
        panel.add(box);
        sliders.put(name, s);
    }

    void setSlider(String name, int v) {
        JSlider s = sliders.get(name);
        if (s != null) s.setValue(v);
    }

    // =====================================================================
    //  Presets
    // =====================================================================
    void applyPreset(String name) {
        // sensible defaults first
        setSlider("Sensor angle", 225); setSlider("Sensor distance", 9); setSlider("Turn angle", 450);
        setSlider("Step size", 10); setSlider("Wobble (random turns)", 0);
        setSlider("Deposit", 50); setSlider("Decay", 100); setSlider("Diffusion", 100);
        setSlider("Repulsion between species", 100); setSlider("Food strength", 10);
        speciesBox.setSelectedIndex(0); spawnBox.setSelectedItem("Random"); agentBox.setSelectedIndex(3);
        boolean keepWorld = false;

        switch (name) {
            case "Classic Network":
                break;
            case "Fine Mesh":
                setSlider("Sensor distance", 4); setSlider("Turn angle", 225); setSlider("Decay", 50);
                agentBox.setSelectedIndex(4);
                break;
            case "Thick Veins":
                setSlider("Sensor angle", 300); setSlider("Sensor distance", 22); setSlider("Turn angle", 300);
                setSlider("Step size", 15); setSlider("Deposit", 80); setSlider("Decay", 40);
                break;
            case "Labyrinth":
                setSlider("Sensor angle", 450); setSlider("Sensor distance", 12); setSlider("Turn angle", 450);
                setSlider("Wobble (random turns)", 5); setSlider("Decay", 60);
                break;
            case "Restless Cells":
                setSlider("Sensor angle", 225); setSlider("Sensor distance", 12); setSlider("Turn angle", 900);
                setSlider("Decay", 150);
                break;
            case "Expanding Ring":
                spawnBox.setSelectedItem("Ring (outward)"); agentBox.setSelectedIndex(2);
                setSlider("Sensor distance", 15); setSlider("Decay", 30);
                break;
            case "Three Tribes":
                speciesBox.setSelectedIndex(2); spawnBox.setSelectedItem("Species sectors");
                setSlider("Repulsion between species", 150); agentBox.setSelectedIndex(4);
                break;
            case "Two Rivals":
                speciesBox.setSelectedIndex(1); setSlider("Repulsion between species", 250);
                setSlider("Sensor distance", 14); setSlider("Decay", 70);
                break;
            case "Transport Network":
                agentBox.setSelectedIndex(1); spawnBox.setSelectedItem("Random");
                setSlider("Decay", 300); setSlider("Food strength", 15); setSlider("Sensor distance", 12);
                synchronized (lock) { Arrays.fill(sim.wall, false); }
                sim.food.clear();
                scatterFood(16);
                keepWorld = true;
                break;
            case "Maze Explorer":
                agentBox.setSelectedIndex(3); spawnBox.setSelectedItem("Random");
                setSlider("Decay", 100); setSlider("Food strength", 20); setSlider("Sensor distance", 9);
                setSlider("Sensor angle", 300);
                wrapBox.setSelected(false); params.wrap = false;
                buildMaze();
                keepWorld = true;
                break;
        }
        if (!name.equals("Maze Explorer")) {
            wrapBox.setSelected(true); params.wrap = true;
        }
        reset(!keepWorld);
    }

    void scatterFood(int n) {
        Sim s = sim;
        Random r = new Random();
        int margin = Math.max(20, s.W / 12);
        for (int i = 0; i < n; i++) {
            s.food.add(new int[]{margin + r.nextInt(s.W - 2 * margin), margin + r.nextInt(s.H - 2 * margin), foodRadius});
        }
    }

    /** Carves a random perfect maze into the wall map, with food at two opposite corners. */
    void buildMaze() {
        synchronized (lock) {
            Sim s = sim;
            Arrays.fill(s.wall, true);
            s.food.clear();
            int cell = Math.max(24, s.W / 16);
            int cols = s.W / cell, rows = s.H / cell;
            int offX = (s.W - cols * cell) / 2, offY = (s.H - rows * cell) / 2;
            int corridor = Math.max(6, cell * 2 / 3);
            boolean[] seen = new boolean[cols * rows];
            Deque<int[]> stack = new ArrayDeque<>();
            Random r = new Random();
            stack.push(new int[]{0, 0});
            seen[0] = true;
            carveCell(s, offX, offY, cell, corridor, 0, 0);
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            while (!stack.isEmpty()) {
                int[] cur = stack.peek();
                List<int[]> opts = new ArrayList<>();
                for (int[] d : dirs) {
                    int nx = cur[0] + d[0], ny = cur[1] + d[1];
                    if (nx >= 0 && ny >= 0 && nx < cols && ny < rows && !seen[ny * cols + nx]) opts.add(new int[]{nx, ny});
                }
                if (opts.isEmpty()) { stack.pop(); continue; }
                int[] nxt = opts.get(r.nextInt(opts.size()));
                seen[nxt[1] * cols + nxt[0]] = true;
                // carve the passage between cur and nxt
                int x0 = Math.min(cur[0], nxt[0]), y0 = Math.min(cur[1], nxt[1]);
                int x1 = Math.max(cur[0], nxt[0]), y1 = Math.max(cur[1], nxt[1]);
                int pad = (cell - corridor) / 2;
                carveRect(s, offX + x0 * cell + pad, offY + y0 * cell + pad,
                        offX + x1 * cell + pad + corridor, offY + y1 * cell + pad + corridor);
                stack.push(nxt);
            }
            int half = cell / 2;
            s.food.add(new int[]{offX + half, offY + half, Math.min(foodRadius, corridor / 2 - 1)});
            s.food.add(new int[]{offX + (cols - 1) * cell + half, offY + (rows - 1) * cell + half,
                    Math.min(foodRadius, corridor / 2 - 1)});
            s.clearTrails();
        }
    }

    void carveCell(Sim s, int offX, int offY, int cell, int corridor, int cx, int cy) {
        int pad = (cell - corridor) / 2;
        carveRect(s, offX + cx * cell + pad, offY + cy * cell + pad,
                offX + cx * cell + pad + corridor, offY + cy * cell + pad + corridor);
    }

    void carveRect(Sim s, int x0, int y0, int x1, int y1) {
        for (int y = Math.max(0, y0); y < Math.min(s.H, y1); y++)
            for (int x = Math.max(0, x0); x < Math.min(s.W, x1); x++)
                s.wall[y * s.W + x] = false;
    }

    // =====================================================================
    //  Reset & main loop
    // =====================================================================
    void reset(boolean clearWorld) {
        gridSize = GRID_VALS[gridBox.getSelectedIndex()];
        agentCount = AGENT_VALS[agentBox.getSelectedIndex()];
        speciesCount = speciesBox.getSelectedIndex() + 1;
        spawnPattern = (String) spawnBox.getSelectedItem();

        synchronized (lock) {
            Sim old = sim;
            Sim s = new Sim(gridSize, gridSize, speciesCount, agentCount);
            if (old != null && old.W == s.W && old.H == s.H) {
                // keep the walls and food the user has drawn
                System.arraycopy(old.wall, 0, s.wall, 0, s.N);
                s.food.addAll(old.food);
            }
            s.spawn(spawnPattern, new Random());
            sim = s;
            front = new BufferedImage(s.W, s.H, BufferedImage.TYPE_INT_RGB);
            back = new BufferedImage(s.W, s.H, BufferedImage.TYPE_INT_RGB);
        }
        canvas.repaint();
    }

    void loop() {
        long fpsTimer = System.nanoTime();
        int frames = 0;
        while (true) {
            long t0 = System.nanoTime();
            synchronized (lock) {
                Sim s = sim;
                if (running || stepOnce) {
                    int n = running ? params.stepsPerFrame : 1;
                    for (int k = 0; k < n; k++) s.step(params);
                    stepOnce = false;
                }
                BufferedImage b = back;
                int[] px = ((DataBufferInt) b.getRaster().getDataBuffer()).getData();
                render(s, params, luts, px);
                back = front;
                front = b;
            }
            canvas.repaint();
            frames++;
            long now = System.nanoTime();
            if (now - fpsTimer > 500_000_000L) {
                fps = frames * 1e9 / (now - fpsTimer);
                frames = 0;
                fpsTimer = now;
                SwingUtilities.invokeLater(this::updateStatus);
            }
            long elapsed = (System.nanoTime() - t0) / 1_000_000;
            try { Thread.sleep(Math.max(1, 16 - elapsed)); } catch (InterruptedException e) { return; }
        }
    }

    void updateStatus() {
        Sim s = sim;
        status.setText(String.format("Step %,d   |   %,d agents   |   %d species   |   %d × %d world   |   %.0f fps   |   %s",
                s.steps, s.agents, s.species, s.W, s.H, fps, running ? "running" : "paused"));
    }

    void savePng() {
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File("physarum_" + sim.steps + ".png"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            BufferedImage img;
            synchronized (lock) {
                Sim s = sim;
                img = new BufferedImage(s.W, s.H, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = img.createGraphics();
                g.drawImage(front, 0, 0, null);
                drawFood(g, s, 1, 0, 0);
                g.dispose();
            }
            File f = fc.getSelectedFile();
            if (!f.getName().toLowerCase().endsWith(".png")) f = new File(f.getPath() + ".png");
            ImageIO.write(img, "png", f);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Could not save: " + ex.getMessage());
        }
    }

    static void drawFood(Graphics2D g, Sim s, double scale, int ox, int oy) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        for (int[] f : s.food) {
            double cx = ox + (f[0] + 0.5) * scale, cy = oy + (f[1] + 0.5) * scale, r = Math.max(2, f[2] * scale);
            for (int k = 3; k >= 1; k--) {
                double rr = r * (1 + k * 0.6);
                g.setColor(new Color(255, 255, 255, 25));
                g.fill(new java.awt.geom.Ellipse2D.Double(cx - rr, cy - rr, rr * 2, rr * 2));
            }
            g.setColor(new Color(255, 255, 255, 230));
            g.fill(new java.awt.geom.Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2));
        }
    }

    void showAbout() {
        String html = "<html><body style='width:440px'>"
                + "<h2>Physarum Lab</h2>"
                + "<p><i>Physarum polycephalum</i> is a single-celled slime mould with no brain or nerves, "
                + "yet it builds efficient networks connecting the food sources it finds.</p><br>"
                + "<p>In 2000, Toshiyuki Nakagaki and colleagues showed that it could find the shortest "
                + "route through a maze. In 2010, Atsushi Tero and colleagues arranged oat flakes in the "
                + "pattern of cities around Tokyo; the mould grew a network strikingly similar to the "
                + "real rail system.</p><br>"
                + "<p>This lab uses Jeff Jones's 2010 agent model. Each particle senses the chemical trail "
                + "at three points ahead, turns towards the strongest, steps forward and deposits more "
                + "chemical. The trail diffuses and slowly evaporates. Strong paths get reinforced, weak "
                + "ones fade, and a network emerges from nothing but local rules.</p><br>"
                + "<p><b>Try:</b> load <i>Transport Network</i> or <i>Maze Explorer</i>; add food with a click; "
                + "draw walls; give two or three species a high repulsion and watch them carve up territory. "
                + "Turn angle larger than sensor angle tends to give restless, shifting patterns.</p>"
                + "</body></html>";
        JOptionPane.showMessageDialog(this, html, "About Physarum", JOptionPane.INFORMATION_MESSAGE);
    }

    // =====================================================================
    //  Canvas
    // =====================================================================
    class Canvas extends JPanel {
        double scale = 1; int ox = 0, oy = 0;
        int lastX = -1, lastY = -1;

        Canvas() {
            setBackground(Color.BLACK);
            MouseAdapter m = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { lastX = -1; use(e, true); }
                @Override public void mouseDragged(MouseEvent e) { use(e, false); }
                @Override public void mouseReleased(MouseEvent e) { lastX = -1; }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        void use(MouseEvent e, boolean press) {
            Sim s = sim;
            int x = (int) ((e.getX() - ox) / scale), y = (int) ((e.getY() - oy) / scale);
            if (x < 0 || y < 0 || x >= s.W || y >= s.H) return;
            String tool = (String) toolBox.getSelectedItem();
            boolean erase = "Erase".equals(tool) || SwingUtilities.isRightMouseButton(e);
            if (!erase && "Add food".equals(tool)) {
                if (press) s.food.add(new int[]{x, y, foodRadius});
                return;
            }
            // walls / erase: interpolate along the drag
            int x0 = lastX < 0 ? x : lastX, y0 = lastY < 0 ? y : lastY;
            int steps = Math.max(1, (int) Math.hypot(x - x0, y - y0));
            for (int i = 0; i <= steps; i++) {
                int px = x0 + (x - x0) * i / steps, py = y0 + (y - y0) * i / steps;
                s.paintWall(px, py, brush, !erase);
                if (erase) {
                    s.food.removeIf(f -> Math.hypot(f[0] - px, f[1] - py) <= f[2] + brush);
                }
            }
            lastX = x; lastY = y;
        }

        @Override protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0;
            BufferedImage img = front;
            Sim s = sim;
            if (img == null || s == null) return;
            scale = Math.min(getWidth() / (double) s.W, getHeight() / (double) s.H);
            int w = (int) (s.W * scale), h = (int) (s.H * scale);
            ox = (getWidth() - w) / 2; oy = (getHeight() - h) / 2;
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(img, ox, oy, w, h, null);
            drawFood(g, s, scale, ox, oy);
        }
    }

    // =====================================================================
    //  Entry point
    // =====================================================================
    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("--bench")) { bench(); return; }
        try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); } catch (Exception ignored) { }
        SwingUtilities.invokeLater(() -> new PhysarumLab().setVisible(true));
    }

    /** Headless speed test: runs the simulation and writes a sample image. */
    static void bench() {
        Params p = new Params();
        int[][] luts = buildLuts();
        for (int species = 1; species <= 3; species += 2) {
            Sim s = new Sim(600, 600, species, 200_000);
            s.spawn(species == 1 ? "Random" : "Species sectors", new Random(1));
            int[] px = new int[s.N];
            long t0 = System.nanoTime();
            for (int i = 0; i < 400; i++) s.step(p);
            long t1 = System.nanoTime();
            render(s, p, luts, px);
            System.out.printf("species=%d: %.2f ms/step%n", species, (t1 - t0) / 1e6 / 400);
            try {
                BufferedImage img = new BufferedImage(s.W, s.H, BufferedImage.TYPE_INT_RGB);
                img.setRGB(0, 0, s.W, s.H, px, 0, s.W);
                ImageIO.write(img, "png", new File("bench_species" + species + ".png"));
            } catch (Exception e) { e.printStackTrace(); }
        }
    }
}
