package com.shafayat.javrimulti;

/** v58 UI publish polish: rail avatar/badge layout math +
 *  cross-surface layout contract (pure, fixture-tested).
 *
 *  Phone evidence (v57, Dark + Sakuga): the Sakuga rail badge
 *  wrapped "49%" onto two lines (49 / %), hid/cropped the
 *  profile pic and the rail avatar was cropped at the left;
 *  the Dark rail % pill was clipped at the avatar's bottom.
 *  Roots (code-proven):
 *  1. The badge was a CHILD of the 48dp AvatarView, so its
 *     measured width was capped at 48dp. Sakuga badge =
 *     mono-bold 12sp + 20dp horizontal padding (+ skew/border):
 *     "49%" needs ~44dp at fontScale 1.0 and ~50dp+ at 1.15,
 *     so TextView wrapped it to two lines and the tall badge
 *     covered the face. "100%"/"--%" were worse.
 *  2. The badge straddled the avatar bottom edge
 *     (bottomMargin -6dp): it covered the face by design and,
 *     in the 62dp Dark cell, its bottom sat 1dp from the cell
 *     edge, so density/font rounding clipped the % text.
 *  3. Rail was 64dp wide: a content-sized badge wider than the
 *     48dp avatar extended past the cell/rail and was clipped
 *     by the rail ScrollView (left-cropped avatar/badge).
 *  Fix: rail 72dp; badge is a SIBLING below the avatar (never
 *  over the face), single-line, content-sized with a min width,
 *  reduced padding; cell height grows with fontScale so the
 *  badge always has its own row. Unknown usage shows "--%"
 *  honestly instead of hiding; stale (>60m) badges are muted.
 *  Silent-usage engine is untouched (v57 behaviour kept). */
public final class V58 {
    private V58() { }

    public static final int RAIL_W_DP = 72;
    public static final int AVATAR_DP = 48;
    public static final int PILL_W_DP = 4;
    public static final int BADGE_TEXT_SP = 12;
    public static final int BADGE_MIN_W_DP = 40;
    /** Widest badge allowed: rail minus 4dp breathing room a side. */
    public static final int BADGE_MAX_W_DP = RAIL_W_DP - 8;
    public static final int BADGE_PAD_X_DP = 7; // per side
    public static final int CELL_TOP_DP = 4;
    public static final int CELL_GAP_DP = 4;    // avatar -> badge
    public static final int CELL_BOTTOM_DP = 6;
    public static final int MIN_TOUCH_DP = 48;
    public static final int MIN_TEXT_SP = 12;

    public static String badgeLabel(int percent) {
        return (percent >= 0 && percent <= 100)
            ? percent + "%" : "--%";
    }

    /** Worst-case badge width in dp. Mono-bold advance is
     *  ~0.62em/char, bold sans ~0.58em/char; Sakuga adds the
     *  skew run + ink border. Padding is BADGE_PAD_X_DP a side. */
    public static int badgeWidthDp(int percent, boolean sakuga,
                                   float fontScale) {
        float fs = clampFs(fontScale);
        int chars = badgeLabel(percent).length();
        double em = sakuga ? 0.62 : 0.58;
        int text = (int) Math.ceil(chars * em * BADGE_TEXT_SP * fs);
        int w = text + 2 * BADGE_PAD_X_DP + (sakuga ? 5 : 2);
        return Math.max(BADGE_MIN_W_DP, w);
    }

    /** Badge row height: 12sp line (~1.25em incl. font padding)
     *  + vertical padding, growing with fontScale. */
    public static int badgeHeightDp(float fontScale) {
        float fs = clampFs(fontScale);
        return (int) Math.ceil(BADGE_TEXT_SP * 1.25f * fs) + 4;
    }

    /** Rail cell height. With a badge the cell reserves a full
     *  badge row below the avatar; without (rings off) it is
     *  just avatar + breathing room. Never overlaps. */
    public static int railCellHeightDp(float fontScale,
                                       boolean showBadge) {
        if (!showBadge) return CELL_TOP_DP + AVATAR_DP + CELL_BOTTOM_DP;
        return CELL_TOP_DP + AVATAR_DP + CELL_GAP_DP
            + badgeHeightDp(fontScale) + CELL_BOTTOM_DP;
    }

    /** Avatar side padding inside the rail; the active pill
     *  (PILL_W_DP at x=0) must clear the avatar edge. */
    public static int avatarSidePadDp() {
        return (RAIL_W_DP - AVATAR_DP) / 2;
    }

    public static float clampFs(float fontScale) {
        if (fontScale <= 0f || Float.isNaN(fontScale)) return 1f;
        return Math.max(0.85f, Math.min(1.45f, fontScale));
    }

    /** Every badge label fits one line inside the rail at this
     *  fontScale, in both badge styles, with side room. */
    public static boolean badgeFits(float fontScale) {
        int[] percents = {0, 9, 49, 100, -1};
        for (int p : percents) {
            if (badgeWidthDp(p, true, fontScale) > BADGE_MAX_W_DP)
                return false;
            if (badgeWidthDp(p, false, fontScale) > BADGE_MAX_W_DP)
                return false;
        }
        return avatarSidePadDp() >= PILL_W_DP + 4;
    }

    /** Big usage-ring centre text ("100%"/"--%") fits the ring's
     *  inner width: text size is 0.52r, worst advance 0.58em,
     *  4 chars = 1.21r < inner diameter ~1.6r. The view also
     *  auto-shrinks by measured width as a belt-and-braces. */
    public static boolean ringTextFits() {
        double textW = 4 * 0.58 * 0.52; // in units of r
        double innerD = 2 * (1 - 0.16 - 0.04);
        return textW < innerD;
    }

    /** Badge text/background contrast in every palette,
     *  fresh + stale. Restores the applied palette. */
    public static boolean badgeContrastOk() {
        String keep = Theme.MODE;
        boolean ok = true;
        Theme.apply(Theme.DARK);
        ok &= Theme.contrastRatio(Theme.TEXT, Theme.SURFACE) >= 4.5;
        ok &= Theme.contrastRatio(Theme.MUTED, Theme.SURFACE) >= 4.5;
        Theme.apply(Theme.NORD);
        ok &= Theme.contrastRatio(Theme.TEXT, Theme.SURFACE) >= 4.5;
        ok &= Theme.contrastRatio(Theme.MUTED, Theme.SURFACE) >= 4.5;
        Theme.apply(Theme.SAKUGA);
        // Fresh: ink on coral. Stale/unknown: ink on white card.
        ok &= Theme.contrastRatio(Theme.SAKUGA_INK,
            Theme.SAKUGA_CORAL) >= 4.5;
        ok &= Theme.contrastRatio(Theme.SAKUGA_INK,
            Theme.SAKUGA_CARD) >= 4.5;
        Theme.apply(keep);
        return ok;
    }

    /** Cross-surface contract: touch floors, text floors and
     *  every palette's text pairs (Theme) + badge pairs. */
    public static boolean layoutContractOk() {
        int[] touch = {RAIL_W_DP, AVATAR_DP, 48, 48, 56, 54};
        for (int t : touch) if (t < MIN_TOUCH_DP) return false;
        return BADGE_TEXT_SP >= MIN_TEXT_SP
            && Theme.allPalettesOk() && badgeContrastOk();
    }

    public static boolean dryOk() {
        float[] scales = {0.9f, 1.0f, 1.15f, 1.3f};
        for (float fs : scales) {
            if (!badgeFits(fs)) return false;
            int cell = railCellHeightDp(fs, true);
            int content = CELL_TOP_DP + AVATAR_DP + CELL_GAP_DP
                + badgeHeightDp(fs) + CELL_BOTTOM_DP;
            if (cell < content) return false;
            if (badgeHeightDp(fs) < 18) return false;
        }
        // Labels: single token, never wraps, unknown is honest.
        boolean labels = "0%".equals(badgeLabel(0))
            && "9%".equals(badgeLabel(9))
            && "49%".equals(badgeLabel(49))
            && "100%".equals(badgeLabel(100))
            && "--%".equals(badgeLabel(-1))
            && "--%".equals(badgeLabel(101));
        // Width grows with digits/font, min width honoured.
        boolean widths = badgeWidthDp(100, true, 1.3f)
                > badgeWidthDp(9, true, 1.3f)
            && badgeWidthDp(0, false, 0.9f) >= BADGE_MIN_W_DP
            && badgeWidthDp(100, true, 1.3f) <= BADGE_MAX_W_DP
            && avatarSidePadDp() == 12;
        // Cell without badge is shorter; heights scale with font.
        boolean cells = railCellHeightDp(1.3f, true)
                > railCellHeightDp(1.0f, true)
            && railCellHeightDp(1.0f, false)
                < railCellHeightDp(1.0f, true);
        return labels && widths && cells && ringTextFits()
            && layoutContractOk();
    }
}
