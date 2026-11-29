package com.dsh.unzip;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 视觉基础：色板、圆角、阴影、图标。整体抄 dsh-go 的深色胶囊风格。 */
final class Kit {

    static int BG_TOP = 0xFFF2F2F7;
    static int BG_BOTTOM = 0xFFF2F2F7;
    static int SURFACE = 0xFFFFFFFF;
    static int SURFACE_2 = 0xFFF2F2F7;
    static int STROKE = 0xFFE5E5EA;
    static int TEXT = 0xFF1C1C1E;
    static int TEXT_2 = 0xFF8E8E93;
    static int TEXT_3 = 0xFFAEAEB2;
    static int ACCENT = 0xFF007AFF;
    static int YELLOW = 0xFFFFCC00;
    static int INK = 0xFFF9F9F9;
    static int PAGE_BG = 0xFFF2F2F7;
    static int DIVIDER = 0xFFE5E5EA;
    static int FOLDER_BLUE = 0xFF007AFF;
    static int HAZARD = 0xFF007AFF;
    static int RED = 0xFFFF3B30;
    static int FILL = 0x1F767680;
    static int SEPARATOR = 0xFFE5E5EA;
    static int NAV_BG = 0xFFF9F9F9;
    static int ACCENT_SOFT = 0xFFEAF3FF;
    static int GREEN = 0xFF34C759;
    static final int AMBER = 0xFFE0A458;

    static final Typeface REG = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface BOLD = Typeface.create("sans-serif", Typeface.BOLD);

    private Kit() {
    }

    /** 浅色 / 深色两套 iOS 配色。 */
    static void applyTheme(boolean dark) {
        if (dark) {
            BG_TOP = 0xFF000000;
            BG_BOTTOM = 0xFF000000;
            SURFACE = 0xFF1C1C1E;
            SURFACE_2 = 0xFF2C2C2E;
            STROKE = 0xFF38383A;
            TEXT = 0xFFFFFFFF;
            TEXT_2 = 0xFF8E8E93;
            TEXT_3 = 0xFF636366;
            ACCENT = 0xFF0A84FF;
            ACCENT_SOFT = 0xFF0A2A44;
            INK = 0xFF1C1C1E;
            NAV_BG = 0xFF1C1C1E;
            PAGE_BG = 0xFF000000;
            DIVIDER = 0xFF38383A;
            SEPARATOR = 0xFF38383A;
            FILL = 0x3D767680;
            FOLDER_BLUE = 0xFF0A84FF;
            GREEN = 0xFF30D158;
            RED = 0xFFFF453A;
            YELLOW = 0xFFFFD60A;
            HAZARD = 0xFF0A84FF;
        } else {
            BG_TOP = 0xFFF2F2F7;
            BG_BOTTOM = 0xFFF2F2F7;
            SURFACE = 0xFFFFFFFF;
            SURFACE_2 = 0xFFF2F2F7;
            STROKE = 0xFFE5E5EA;
            TEXT = 0xFF1C1C1E;
            TEXT_2 = 0xFF8E8E93;
            TEXT_3 = 0xFFAEAEB2;
            ACCENT = 0xFF007AFF;
            ACCENT_SOFT = 0xFFEAF3FF;
            INK = 0xFFF9F9F9;
            NAV_BG = 0xFFF9F9F9;
            PAGE_BG = 0xFFF2F2F7;
            DIVIDER = 0xFFE5E5EA;
            SEPARATOR = 0xFFE5E5EA;
            FILL = 0x1F767680;
            FOLDER_BLUE = 0xFF007AFF;
            GREEN = 0xFF34C759;
            RED = 0xFFFF3B30;
            YELLOW = 0xFFFFCC00;
            HAZARD = 0xFF007AFF;
        }
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable round(Context c, int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    static GradientDrawable roundStroke(Context c, int color, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable g = round(c, color, radiusDp);
        g.setStroke(Math.max(1, dp(c, strokeDp)), strokeColor);
        return g;
    }

    static GradientDrawable background(Context c) {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{BG_TOP, BG_BOTTOM});
    }

    /** iOS 分组卡片：白底、圆角 10。 */
    static GradientDrawable card(Context c) {
        return round(c, SURFACE, 10);
    }

    /** 0.5dp 分隔线。 */
    static View hairline(Context c, int color, int leftDp) {
        View v = new View(c);
        v.setBackgroundColor(color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 0.5f)));
        return v;
    }

    static TextView text(Context c, String s, float sp, int color, Typeface tf) {
        TextView v = new TextView(c);
        v.setText(s);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        v.setTypeface(tf);
        v.setIncludeFontPadding(false);
        return v;
    }

    /** 顶栏那种圆形按钮。 */
    static View circleButton(Context c, final int icon, View.OnClickListener click) {
        final IconView v = new IconView(c, icon, TEXT, Kit.SURFACE);
        int size = dp(c, 44);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        v.setLayoutParams(lp);
        v.setOnClickListener(click);
        return v;
    }

    /** 胶囊按钮：filled=true 用强调色。 */
    static TextView pill(Context c, String label, boolean filled) {
        TextView v = text(c, label, 14, filled ? 0xFF11131A : TEXT, MED);
        v.setGravity(android.view.Gravity.CENTER);
        v.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        v.setBackground(filled ? round(c, ACCENT, 10) : round(c, SURFACE, 10));
        v.setClickable(true);
        return v;
    }

    static View space(Context c, int hDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(c, hDp)));
        return v;
    }

    /** 列表行左侧的圆角图标块。 */
    static IconView badge(Context c, int icon, int tint, int sizeDp) {
        IconView v = new IconView(c, icon, tint, (tint & 0x00FFFFFF) | 0x26000000);
        int s = dp(c, sizeDp);
        v.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        return v;
    }

    static int tintFor(boolean dir, String name) {
        if (dir) {
            return 0xFF7FB2F0;
        }
        String n = name.toLowerCase();
        if (n.endsWith(".zip") || n.endsWith(".7z") || n.endsWith(".rar") || n.endsWith(".tar")
                || n.endsWith(".gz") || n.endsWith(".bz2") || n.endsWith(".xz")) {
            return AMBER;
        }
        if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".webp")
                || n.endsWith(".gif")) {
            return 0xFF6EE7B7;
        }
        if (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".mov")) {
            return 0xFFC4B5FD;
        }
        if (n.endsWith(".mp3") || n.endsWith(".flac") || n.endsWith(".wav") || n.endsWith(".m4a")) {
            return 0xFFF0ABFC;
        }
        if (n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".pdf") || n.endsWith(".doc")
                || n.endsWith(".docx")) {
            return 0xFF93C5FD;
        }
        if (n.endsWith(".apk")) {
            return 0xFFFCA5A5;
        }
        return 0xFF9AA1B2;
    }

    static int iconFor(boolean dir, String name) {
        if (dir) {
            return IconView.FOLDER;
        }
        String n = name.toLowerCase();
        if (n.endsWith(".zip") || n.endsWith(".7z") || n.endsWith(".rar") || n.endsWith(".tar")
                || n.endsWith(".gz") || n.endsWith(".bz2") || n.endsWith(".xz")) {
            return IconView.ARCHIVE;
        }
        if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".webp")
                || n.endsWith(".gif")) {
            return IconView.IMAGE;
        }
        if (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".mov")) {
            return IconView.VIDEO;
        }
        if (n.endsWith(".mp3") || n.endsWith(".flac") || n.endsWith(".wav") || n.endsWith(".m4a")) {
            return IconView.MUSIC;
        }
        if (n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".pdf")) {
            return IconView.DOC;
        }
        return IconView.FILE;
    }

    /** 明日方舟式切角面板：右上、左下各切一刀。 */
    static Drawable chamfer(Context c, int color, float cutDp) {
        return new Chamfer(c, color, cutDp, 0, 0f);
    }

    static Drawable chamferStroke(Context c, int color, float cutDp, int strokeColor, float strokeDp) {
        return new Chamfer(c, color, cutDp, strokeColor, strokeDp);
    }

    /** 警示斜纹条。 */
    static Drawable hazard(Context c, int bg, int line, float widthDp, float gapDp) {
        return new Hazard(bg, line, dp(c, widthDp), dp(c, gapDp));
    }

    /** 居中裁切填充的图片背景。 */
    static final class CropDrawable extends Drawable {
        private final android.graphics.Bitmap bmp;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

        CropDrawable(android.graphics.Bitmap bmp) {
            this.bmp = bmp;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) {
                return;
            }
            float scale = Math.max(b.width() / (float) bmp.getWidth(),
                    b.height() / (float) bmp.getHeight());
            float dx = b.left + (b.width() - bmp.getWidth() * scale) / 2f;
            float dy = b.top + (b.height() - bmp.getHeight() * scale) / 2f;
            canvas.save();
            canvas.clipRect(b);
            canvas.translate(dx, dy);
            canvas.scale(scale, scale);
            canvas.drawBitmap(bmp, 0, 0, paint);
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
            paint.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.OPAQUE;
        }
    }

    static final class Chamfer extends Drawable {
        private final Path path = new Path();
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float cut;
        private final boolean hasStroke;

        Chamfer(Context c, int color, float cutDp, int strokeColor, float strokeDp) {
            cut = dp(c, cutDp);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(color);
            hasStroke = strokeDp > 0;
            if (hasStroke) {
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(dp(c, strokeDp));
                stroke.setColor(strokeColor);
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            path.reset();
            float k = Math.min(cut, Math.min(b.width(), b.height()) / 3f);
            path.moveTo(b.left, b.top);
            path.lineTo(b.right - k, b.top);
            path.lineTo(b.right, b.top + k);
            path.lineTo(b.right, b.bottom);
            path.lineTo(b.left + k, b.bottom);
            path.lineTo(b.left, b.bottom - k);
            path.close();
            canvas.drawPath(path, fill);
            if (hasStroke) {
                canvas.drawPath(path, stroke);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            fill.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.OPAQUE;
        }
    }

    static final class Hazard extends Drawable {
        private final int bg;
        private final int line;
        private final float width;
        private final float gap;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Hazard(int bg, int line, float width, float gap) {
            this.bg = bg;
            this.line = line;
            this.width = width;
            this.gap = gap;
            p.setStrokeWidth(width);
            p.setColor(line);
            p.setStyle(Paint.Style.STROKE);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            canvas.drawColor(bg);
            float step = width + gap;
            for (float x = b.left - b.height(); x < b.right + b.height(); x += step) {
                canvas.drawLine(x, b.bottom, x + b.height(), b.top, p);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            p.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.OPAQUE;
        }
    }

    static String size(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double k = bytes / 1024.0;
        if (k < 1024) {
            return String.format(java.util.Locale.US, "%.0f KB", k);
        }
        double m = k / 1024.0;
        if (m < 1024) {
            return String.format(java.util.Locale.US, "%.1f MB", m);
        }
        return String.format(java.util.Locale.US, "%.2f GB", m / 1024.0);
    }

    static String date(long ms) {
        return new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                .format(new java.util.Date(ms));
    }

    /** 手绘线条图标，省掉一堆 png。 */
    static final class IconView extends View {

        static final int FOLDER = 1, FILE = 2, ARCHIVE = 3, IMAGE = 4, VIDEO = 5,
                MUSIC = 6, DOC = 7, MENU = 8, GRID = 9, GEAR = 10, PLUS = 11, SEARCH = 12,
                SORT = 13, CHEVRON = 14, MORE = 15, TRASH = 16, SHARE = 17, INFO = 18,
                CUT = 19, COPY = 20, EDIT = 21, ZIPPER = 22, BACK = 23, STAR = 24,
                FOLDER_FILLED = 25, CAMERA = 26, GALLERY = 27, CLOSE = 28,
                PLAY = 29, PAUSE = 30, PREV = 31, NEXT = 32, BUBBLE = 33,
                AIRPLAY = 34, LIST = 35, SHUFFLE = 36, REPEAT = 37, STAR_FILLED = 38;

        private final int glyph;
        private final int color;
        private final int badgeColor;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        IconView(Context c, int glyph, int color, int badgeColor) {
            super(c);
            this.glyph = glyph;
            this.color = color;
            this.badgeColor = badgeColor;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            float r = Math.min(w, h) / 2f;
            if (Color.alpha(badgeColor) > 0) {
                Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
                bg.setColor(badgeColor);
                canvas.drawRoundRect(new RectF(0, 0, w, h), r * 0.62f, r * 0.62f, bg);
            }
            float s = Math.min(w, h);
            float cx = w / 2f, cy = h / 2f;
            p.setColor(color);
            p.setStrokeWidth(Math.max(2f, s * 0.062f));
            path.reset();
            canvas.save();
            canvas.translate(cx - s / 2f, cy - s / 2f);
            drawGlyph(canvas, s);
            canvas.restore();
        }

        private void drawGlyph(Canvas canvas, float s) {
            float u = s;
            switch (glyph) {
                case FOLDER:
                    path.addRoundRect(new RectF(u * 0.14f, u * 0.40f, u * 0.86f, u * 0.80f),
                            u * 0.06f, u * 0.06f, Path.Direction.CW);
                    canvas.drawPath(path, p);
                    path.reset();
                    path.moveTo(u * 0.22f, u * 0.40f);
                    path.lineTo(u * 0.22f, u * 0.30f);
                    path.lineTo(u * 0.44f, u * 0.30f);
                    path.lineTo(u * 0.52f, u * 0.40f);
                    canvas.drawPath(path, p);
                    break;
                case ARCHIVE:
                case ZIPPER:
                    canvas.drawRoundRect(new RectF(u * 0.20f, u * 0.26f, u * 0.80f, u * 0.80f),
                            u * 0.08f, u * 0.08f, p);
                    canvas.drawLine(u * 0.20f, u * 0.44f, u * 0.80f, u * 0.44f, p);
                    canvas.drawLine(u * 0.50f, u * 0.26f, u * 0.50f, u * 0.44f, p);
                    canvas.drawLine(u * 0.50f, u * 0.62f, u * 0.50f, u * 0.70f, p);
                    break;
                case FILE:
                case DOC:
                    path.moveTo(u * 0.30f, u * 0.16f);
                    path.lineTo(u * 0.62f, u * 0.16f);
                    path.lineTo(u * 0.78f, u * 0.32f);
                    path.lineTo(u * 0.78f, u * 0.84f);
                    path.lineTo(u * 0.30f, u * 0.84f);
                    path.close();
                    canvas.drawPath(path, p);
                    canvas.drawLine(u * 0.38f, u * 0.50f, u * 0.68f, u * 0.50f, p);
                    canvas.drawLine(u * 0.38f, u * 0.64f, u * 0.68f, u * 0.64f, p);
                    break;
                case IMAGE:
                    canvas.drawRoundRect(new RectF(u * 0.18f, u * 0.26f, u * 0.82f, u * 0.76f),
                            u * 0.08f, u * 0.08f, p);
                    canvas.drawCircle(u * 0.36f, u * 0.42f, u * 0.06f, p);
                    path.moveTo(u * 0.24f, u * 0.70f);
                    path.lineTo(u * 0.44f, u * 0.52f);
                    path.lineTo(u * 0.60f, u * 0.66f);
                    path.lineTo(u * 0.70f, u * 0.58f);
                    path.lineTo(u * 0.78f, u * 0.66f);
                    canvas.drawPath(path, p);
                    break;
                case VIDEO:
                    canvas.drawRoundRect(new RectF(u * 0.16f, u * 0.30f, u * 0.84f, u * 0.72f),
                            u * 0.08f, u * 0.08f, p);
                    path.moveTo(u * 0.44f, u * 0.40f);
                    path.lineTo(u * 0.62f, u * 0.51f);
                    path.lineTo(u * 0.44f, u * 0.62f);
                    path.close();
                    canvas.drawPath(path, p);
                    break;
                case MUSIC:
                    canvas.drawLine(u * 0.42f, u * 0.28f, u * 0.42f, u * 0.68f, p);
                    canvas.drawLine(u * 0.42f, u * 0.28f, u * 0.68f, u * 0.22f, p);
                    canvas.drawLine(u * 0.68f, u * 0.22f, u * 0.68f, u * 0.60f, p);
                    canvas.drawCircle(u * 0.34f, u * 0.70f, u * 0.08f, p);
                    canvas.drawCircle(u * 0.60f, u * 0.62f, u * 0.08f, p);
                    break;
                case MENU:
                    canvas.drawLine(u * 0.28f, u * 0.38f, u * 0.72f, u * 0.38f, p);
                    canvas.drawLine(u * 0.28f, u * 0.50f, u * 0.72f, u * 0.50f, p);
                    canvas.drawLine(u * 0.28f, u * 0.62f, u * 0.60f, u * 0.62f, p);
                    break;
                case SEARCH:
                    canvas.drawCircle(u * 0.46f, u * 0.44f, u * 0.20f, p);
                    canvas.drawLine(u * 0.60f, u * 0.58f, u * 0.74f, u * 0.72f, p);
                    break;
                case GEAR:
                    canvas.drawCircle(u * 0.50f, u * 0.50f, u * 0.16f, p);
                    for (int i = 0; i < 8; i++) {
                        double a = Math.PI * 2 * i / 8;
                        float x1 = (float) (u * 0.50f + Math.cos(a) * u * 0.26f);
                        float y1 = (float) (u * 0.50f + Math.sin(a) * u * 0.26f);
                        float x2 = (float) (u * 0.50f + Math.cos(a) * u * 0.33f);
                        float y2 = (float) (u * 0.50f + Math.sin(a) * u * 0.33f);
                        canvas.drawLine(x1, y1, x2, y2, p);
                    }
                    break;
                case PLUS:
                    canvas.drawLine(u * 0.30f, u * 0.50f, u * 0.70f, u * 0.50f, p);
                    canvas.drawLine(u * 0.50f, u * 0.30f, u * 0.50f, u * 0.70f, p);
                    break;
                case SORT:
                    canvas.drawLine(u * 0.28f, u * 0.36f, u * 0.66f, u * 0.36f, p);
                    canvas.drawLine(u * 0.28f, u * 0.50f, u * 0.56f, u * 0.50f, p);
                    canvas.drawLine(u * 0.28f, u * 0.64f, u * 0.46f, u * 0.64f, p);
                    break;
                case CHEVRON:
                    path.moveTo(u * 0.42f, u * 0.36f);
                    path.lineTo(u * 0.58f, u * 0.50f);
                    path.lineTo(u * 0.42f, u * 0.64f);
                    canvas.drawPath(path, p);
                    break;
                case BACK:
                    path.moveTo(u * 0.56f, u * 0.32f);
                    path.lineTo(u * 0.38f, u * 0.50f);
                    path.lineTo(u * 0.56f, u * 0.68f);
                    canvas.drawPath(path, p);
                    break;
                case MORE:
                    canvas.drawCircle(u * 0.32f, u * 0.50f, u * 0.045f, dot());
                    canvas.drawCircle(u * 0.50f, u * 0.50f, u * 0.045f, dot());
                    canvas.drawCircle(u * 0.68f, u * 0.50f, u * 0.045f, dot());
                    break;
                case GRID:
                    canvas.drawRect(u * 0.26f, u * 0.26f, u * 0.46f, u * 0.46f, p);
                    canvas.drawRect(u * 0.54f, u * 0.26f, u * 0.74f, u * 0.46f, p);
                    canvas.drawRect(u * 0.26f, u * 0.54f, u * 0.46f, u * 0.74f, p);
                    canvas.drawRect(u * 0.54f, u * 0.54f, u * 0.74f, u * 0.74f, p);
                    break;
                case TRASH:
                    canvas.drawLine(u * 0.30f, u * 0.34f, u * 0.70f, u * 0.34f, p);
                    canvas.drawLine(u * 0.40f, u * 0.26f, u * 0.60f, u * 0.26f, p);
                    canvas.drawRect(u * 0.34f, u * 0.34f, u * 0.66f, u * 0.76f, p);
                    break;
                case SHARE:
                    path.moveTo(u * 0.50f, u * 0.24f);
                    path.lineTo(u * 0.50f, u * 0.58f);
                    canvas.drawPath(path, p);
                    path.reset();
                    path.moveTo(u * 0.36f, u * 0.38f);
                    path.lineTo(u * 0.50f, u * 0.24f);
                    path.lineTo(u * 0.64f, u * 0.38f);
                    canvas.drawPath(path, p);
                    path.reset();
                    path.moveTo(u * 0.28f, u * 0.52f);
                    path.lineTo(u * 0.28f, u * 0.76f);
                    path.lineTo(u * 0.72f, u * 0.76f);
                    path.lineTo(u * 0.72f, u * 0.52f);
                    canvas.drawPath(path, p);
                    break;
                case INFO:
                    canvas.drawCircle(u * 0.50f, u * 0.50f, u * 0.26f, p);
                    canvas.drawLine(u * 0.50f, u * 0.46f, u * 0.50f, u * 0.64f, p);
                    canvas.drawCircle(u * 0.50f, u * 0.36f, u * 0.025f, dot());
                    break;
                case COPY:
                    canvas.drawRect(u * 0.34f, u * 0.34f, u * 0.66f, u * 0.70f, p);
                    canvas.drawRect(u * 0.26f, u * 0.26f, u * 0.58f, u * 0.58f, p);
                    break;
                case CUT:
                    canvas.drawCircle(u * 0.38f, u * 0.68f, u * 0.08f, p);
                    canvas.drawCircle(u * 0.62f, u * 0.68f, u * 0.08f, p);
                    canvas.drawLine(u * 0.42f, u * 0.62f, u * 0.60f, u * 0.28f, p);
                    canvas.drawLine(u * 0.58f, u * 0.62f, u * 0.40f, u * 0.28f, p);
                    break;
                case FOLDER_FILLED:
                    p.setStyle(Paint.Style.FILL);
                    path.addRoundRect(new RectF(u * 0.12f, u * 0.34f, u * 0.88f, u * 0.80f),
                            u * 0.07f, u * 0.07f, Path.Direction.CW);
                    canvas.drawPath(path, p);
                    path.reset();
                    path.addRoundRect(new RectF(u * 0.12f, u * 0.24f, u * 0.46f, u * 0.42f),
                            u * 0.06f, u * 0.06f, Path.Direction.CW);
                    canvas.drawPath(path, p);
                    p.setStyle(Paint.Style.STROKE);
                    break;
                case CAMERA:
                    canvas.drawRoundRect(new RectF(u * 0.16f, u * 0.32f, u * 0.84f, u * 0.74f),
                            u * 0.10f, u * 0.10f, p);
                    canvas.drawCircle(u * 0.50f, u * 0.52f, u * 0.14f, p);
                    path.reset();
                    path.moveTo(u * 0.32f, u * 0.32f);
                    path.lineTo(u * 0.40f, u * 0.22f);
                    path.lineTo(u * 0.60f, u * 0.22f);
                    path.lineTo(u * 0.68f, u * 0.32f);
                    canvas.drawPath(path, p);
                    break;
                case GALLERY:
                    canvas.drawRoundRect(new RectF(u * 0.16f, u * 0.24f, u * 0.84f, u * 0.76f),
                            u * 0.10f, u * 0.10f, p);
                    path.reset();
                    path.moveTo(u * 0.22f, u * 0.70f);
                    path.lineTo(u * 0.42f, u * 0.50f);
                    path.lineTo(u * 0.56f, u * 0.64f);
                    path.lineTo(u * 0.66f, u * 0.54f);
                    path.lineTo(u * 0.78f, u * 0.68f);
                    canvas.drawPath(path, p);
                    canvas.drawCircle(u * 0.34f, u * 0.38f, u * 0.05f, p);
                    break;
                case CLOSE:
                    canvas.drawLine(u * 0.34f, u * 0.34f, u * 0.66f, u * 0.66f, p);
                    canvas.drawLine(u * 0.66f, u * 0.34f, u * 0.34f, u * 0.66f, p);
                    break;
                case PLAY:
                    p.setStyle(Paint.Style.FILL);
                    path.moveTo(u * 0.34f, u * 0.24f);
                    path.lineTo(u * 0.78f, u * 0.50f);
                    path.lineTo(u * 0.34f, u * 0.76f);
                    path.close();
                    canvas.drawPath(path, p);
                    p.setStyle(Paint.Style.STROKE);
                    break;
                case PAUSE:
                    p.setStyle(Paint.Style.FILL);
                    canvas.drawRoundRect(new RectF(u * 0.31f, u * 0.24f, u * 0.44f, u * 0.76f),
                            u * 0.02f, u * 0.02f, p);
                    canvas.drawRoundRect(new RectF(u * 0.56f, u * 0.24f, u * 0.69f, u * 0.76f),
                            u * 0.02f, u * 0.02f, p);
                    p.setStyle(Paint.Style.STROKE);
                    break;
                case PREV:
                    p.setStyle(Paint.Style.FILL);
                    path.moveTo(u * 0.66f, u * 0.24f);
                    path.lineTo(u * 0.34f, u * 0.50f);
                    path.lineTo(u * 0.66f, u * 0.76f);
                    path.close();
                    canvas.drawPath(path, p);
                    canvas.drawRect(u * 0.26f, u * 0.24f, u * 0.33f, u * 0.76f, p);
                    p.setStyle(Paint.Style.STROKE);
                    break;
                case NEXT:
                    p.setStyle(Paint.Style.FILL);
                    path.moveTo(u * 0.34f, u * 0.24f);
                    path.lineTo(u * 0.66f, u * 0.50f);
                    path.lineTo(u * 0.34f, u * 0.76f);
                    path.close();
                    canvas.drawPath(path, p);
                    canvas.drawRect(u * 0.67f, u * 0.24f, u * 0.74f, u * 0.76f, p);
                    p.setStyle(Paint.Style.STROKE);
                    break;
                case BUBBLE:
                    path.addRoundRect(new RectF(u * 0.18f, u * 0.24f, u * 0.82f, u * 0.66f),
                            u * 0.16f, u * 0.16f, Path.Direction.CW);
                    canvas.drawPath(path, p);
                    path.reset();
                    path.moveTo(u * 0.34f, u * 0.66f);
                    path.lineTo(u * 0.30f, u * 0.80f);
                    path.lineTo(u * 0.48f, u * 0.66f);
                    canvas.drawPath(path, p);
                    break;
                case AIRPLAY:
                    canvas.drawRoundRect(new RectF(u * 0.40f, u * 0.66f, u * 0.60f, u * 0.80f),
                            u * 0.03f, u * 0.03f, p);
                    path.moveTo(u * 0.50f, u * 0.44f);
                    path.lineTo(u * 0.30f, u * 0.66f);
                    path.lineTo(u * 0.70f, u * 0.66f);
                    path.close();
                    canvas.drawPath(path, p);
                    break;
                case LIST:
                    for (int i = 0; i < 3; i++) {
                        float y = u * (0.34f + i * 0.16f);
                        canvas.drawCircle(u * 0.28f, y, u * 0.035f, dot());
                        canvas.drawLine(u * 0.40f, y, u * 0.74f, y, p);
                    }
                    break;
                case SHUFFLE:
                    path.moveTo(u * 0.24f, u * 0.36f);
                    path.lineTo(u * 0.46f, u * 0.36f);
                    path.lineTo(u * 0.66f, u * 0.66f);
                    path.lineTo(u * 0.78f, u * 0.66f);
                    canvas.drawPath(path, p);
                    path.reset();
                    path.moveTo(u * 0.24f, u * 0.66f);
                    path.lineTo(u * 0.46f, u * 0.66f);
                    path.lineTo(u * 0.58f, u * 0.48f);
                    canvas.drawPath(path, p);
                    canvas.drawLine(u * 0.70f, u * 0.60f, u * 0.78f, u * 0.66f, p);
                    canvas.drawLine(u * 0.70f, u * 0.72f, u * 0.78f, u * 0.66f, p);
                    break;
                case REPEAT:
                    path.addRoundRect(new RectF(u * 0.22f, u * 0.30f, u * 0.78f, u * 0.70f),
                            u * 0.14f, u * 0.14f, Path.Direction.CW);
                    canvas.drawPath(path, p);
                    canvas.drawLine(u * 0.66f, u * 0.24f, u * 0.74f, u * 0.32f, p);
                    canvas.drawLine(u * 0.66f, u * 0.40f, u * 0.74f, u * 0.32f, p);
                    break;
                case STAR_FILLED:
                    path.moveTo(u * 0.50f, u * 0.24f);
                    path.lineTo(u * 0.60f, u * 0.43f);
                    path.lineTo(u * 0.81f, u * 0.46f);
                    path.lineTo(u * 0.65f, u * 0.61f);
                    path.lineTo(u * 0.70f, u * 0.82f);
                    path.lineTo(u * 0.50f, u * 0.71f);
                    path.lineTo(u * 0.30f, u * 0.82f);
                    path.lineTo(u * 0.35f, u * 0.61f);
                    path.lineTo(u * 0.19f, u * 0.46f);
                    path.lineTo(u * 0.40f, u * 0.43f);
                    path.close();
                    p.setStyle(Paint.Style.FILL);
                    canvas.drawPath(path, p);
                    p.setStyle(Paint.Style.STROKE);
                    break;
                case STAR:
                    path.moveTo(u * 0.50f, u * 0.26f);
                    path.lineTo(u * 0.59f, u * 0.44f);
                    path.lineTo(u * 0.79f, u * 0.47f);
                    path.lineTo(u * 0.64f, u * 0.61f);
                    path.lineTo(u * 0.68f, u * 0.81f);
                    path.lineTo(u * 0.50f, u * 0.71f);
                    path.lineTo(u * 0.32f, u * 0.81f);
                    path.lineTo(u * 0.36f, u * 0.61f);
                    path.lineTo(u * 0.21f, u * 0.47f);
                    path.lineTo(u * 0.41f, u * 0.44f);
                    path.close();
                    canvas.drawPath(path, p);
                    break;
                case EDIT:
                    canvas.drawLine(u * 0.34f, u * 0.66f, u * 0.44f, u * 0.64f, p);
                    path.moveTo(u * 0.36f, u * 0.68f);
                    path.lineTo(u * 0.62f, u * 0.34f);
                    path.lineTo(u * 0.70f, u * 0.42f);
                    path.lineTo(u * 0.44f, u * 0.76f);
                    path.close();
                    canvas.drawPath(path, p);
                    break;
                default:
                    canvas.drawCircle(u * 0.50f, u * 0.50f, u * 0.22f, p);
                    break;
            }
        }

        private Paint dot() {
            Paint d = new Paint(Paint.ANTI_ALIAS_FLAG);
            d.setColor(color);
            d.setStyle(Paint.Style.FILL);
            return d;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = resolveSize(getSuggestedMinimumWidth(), widthMeasureSpec);
            int h = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
                    ? MeasureSpec.getSize(heightMeasureSpec) : w;
            setMeasuredDimension(w, h);
        }
    }
}
