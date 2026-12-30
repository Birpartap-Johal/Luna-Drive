package app.lunadrive.launcher;

/** Red on black for the night, olive on silver for the day. (A gauge
    colour picker shipped 29 Dec 2026; Johal asked for it removed the
    same evening — he had not wanted it.) */
final class Palette {
    final boolean light;
    final int bg, panel, line, dot, lit, ink, soft, accent, alert, warn, warnInk, over, gaugeInk;
    final int gradA, gradB, bgGradA, bgGradB; // NaviBar gradient; 0 = flat (Classic).

    static final String[] THEMES = {"Classic", "Luna charcoal"};

    Palette(boolean light, int theme) {
        if (theme == 1) {
            // Match the factory NaviBar (Johal, 29 Dec 2026): deep blue
            // gradient bar, white clock, cyan icons. Flat panels take the
            // bar's mid-blue; gauge dots cyan, number white like its clock.
            this.light = false;
            // Johal, 29 Dec 2026: the bar is two colours, purple-navy on
            // the left grading to teal on the right — so Luna Drive grades
            // the same way. Source values are muted/dark because this
            // display (and a phone camera) boosts blue saturation hard:
            // flat #1C3A5E photographed as bright royal blue.
            // Restyled 29 Dec 2026 after Johal's photo of the previous
            // factory launcher: bright blue-to-teal gradient ground with
            // dark navy cards on top, white icons.
            // Bright version was too bright on his display (29 Dec 2026);
            // back to the gradient he called spot on, keeping the dark
            // navy cards from the factory launcher photo.
            // Mockup theme (Johal, 30 Dec 2026, "same to same as this
            // photo"): dark charcoal ground, subtle teal glow, glass tiles,
            // white type, teal accents.
            bg = 0xFF10161B; panel = 0xFF1B262D; line = 0xFF33424B;
            gradA = 0xFF141A20; gradB = 0xFF0C2126;
            bgGradA = gradA; bgGradB = gradB;
            dot = 0xFF3D4E57; lit = 0xFF2FE6D8; gaugeInk = 0xFFFFFFFF;
            ink = 0xFFFFFFFF; soft = 0xFFA9B8BF; accent = 0xFF2FE6D8;
            alert = 0xFFC0222D; warn = 0xFFF5B14C; warnInk = 0xFF17120A;
            over = 0xFFFF6B66;
            return;
        }
        this.light = light;
        gradA = gradB = bgGradA = bgGradB = 0;
        bg = light ? 0xFFC9CCC5 : 0xFF000000;
        panel = light ? 0xFFE6E8E2 : 0xFF1A1415;
        line = light ? 0xFFC3C7BE : 0xFF3A3032;
        dot = light ? 0xFFB0B4AA : 0xFF594E51;
        lit = light ? 0xFF5F5F2E : 0xFFE23642;
        gaugeInk = light ? 0xFF17190D : 0xFFF6F0EE;
        ink = light ? 0xFF17190D : 0xFFF6F0EE;
        soft = light ? 0xFF45483A : 0xFFCBC0BC;
        accent = light ? 0xFF55562A : 0xFFD6BC80;
        alert = light ? 0xFFB3141D : 0xFFC0222D;
        warn = light ? 0xFF8A4A00 : 0xFFF5B14C;
        warnInk = light ? 0xFFFFFFFF : 0xFF17120A;
        over = light ? 0xFFB3141D : 0xFFFF6B66;
    }

    int lowDots() { return light ? 0xFFB56A10 : warn; }
}
