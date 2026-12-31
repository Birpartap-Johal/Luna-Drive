package app.lunadrive.launcher;

/** Two looks only (Johal, 30 Dec 2026): NaviBar blue and Classic
    golden-on-black. The white/light mode was removed completely in
    v1.2.4 — it never worked out on his display. */
final class Palette {
    final int bg, panel, line, dot, lit, ink, soft, accent, alert, warn, warnInk, over, gaugeInk;
    final int gradA, gradB, bgGradA, bgGradB; // NaviBar gradient; 0 = flat (Classic).

    static final String[] THEMES = {"Classic", "NaviBar blue"};

    Palette(int theme) {
        if (theme == 1) {
            // Match the factory NaviBar (Johal, 29 Dec 2026): deep blue
            // gradient bar, white clock, cyan icons. Flat panels take the
            // bar's mid-blue; gauge dots cyan, number white like its clock.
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
            bg = 0xFF2E335E; panel = 0xFF12264D; line = 0xFF3A4A6E;
            gradA = 0xFF2E335E; gradB = 0xFF16454A;
            bgGradA = 0xFF2E335E; bgGradB = 0xFF16454A;
            dot = 0xFF55627E; lit = 0xFF2FE6D8; gaugeInk = 0xFFFFFFFF;
            ink = 0xFFFFFFFF; soft = 0xFFB8CCDD; accent = 0xFFFFFFFF; // Johal 29 Dec 2026: icons white, not cyan.
            alert = 0xFFC0222D; warn = 0xFFF5B14C; warnInk = 0xFF17120A;
            over = 0xFFFF6B66;
            return;
        }
        // Classic golden-on-black.
        gradA = gradB = bgGradA = bgGradB = 0;
        bg = 0xFF000000; panel = 0xFF1A1415; line = 0xFF3A3032;
        dot = 0xFF594E51; lit = 0xFFE23642; gaugeInk = 0xFFF6F0EE;
        ink = 0xFFF6F0EE; soft = 0xFFCBC0BC; accent = 0xFFD6BC80;
        alert = 0xFFC0222D; warn = 0xFFF5B14C; warnInk = 0xFF17120A;
        over = 0xFFFF6B66;
    }

    int lowDots() { return warn; }

    /** Studio-floor sheen under the standing car (v1.2.3): NaviBar
        teal from the bar gradient, Classic from its own accent —
        golden, never teal on Classic. */
    int floorColour() { return Logic.floorColour(gradB, lit, accent); }

    /** Soft glow behind the S badge: neutral silver on pure black
        in both themes — theme tint washed the S ground purple on
        Johal's unit (video f58ab, 31 Dec 2026). */
    int glowColour() { return 0xFF9AA3AD; }

    /** Which grounding profile (HeroArt MODE_*): floor/shadow/
        reflection strengths differ per Light mode. */
    int floorMode() {
        return gradA != 0 ? HeroArt.MODE_NAVY : HeroArt.MODE_DARK;
    }
}
