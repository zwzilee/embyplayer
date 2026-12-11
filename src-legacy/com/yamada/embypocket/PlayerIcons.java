package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 播放器全屏 OSD 专用 24dp 矢量图标：统一几何比例与 1.8px 圆角描边。
 */
final class PlayerIcons extends Drawable {

    static final int BACK = 0, PLAY = 1, PAUSE = 2, REWIND = 3, FORWARD = 4,
            CAMERA = 5, LOCK = 6, SUBTITLE = 7, AUDIO = 8, SPEED = 9,
            FULLSCREEN = 10, MORE = 11, PIP = 12, UNLOCK = 13,
            PREVIOUS = 14, NEXT = 15, SETTINGS = 16, QUEUE = 17, DANMAKU = 18, CROP = 19, FILM = 20;

    private final int kind;
    private final Context context;
    private int intrinsicPx;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint solid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path stroke = new Path();
    private final Path fill = new Path();

    PlayerIcons(Context c, int kind, int color, float strokeWidth) {
        this(c, kind, color, strokeWidth, 24);
    }

    PlayerIcons(Context c, int kind, int color, float strokeWidth, int sizeDp) {
        this.kind = kind;
        this.context = c;
        intrinsicPx = Math.max(1, Ui.dp(c, sizeDp));
        ink.setColor(color);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);
        ink.setStrokeWidth(strokeWidth);
        solid.setColor(color);
        solid.setStyle(Paint.Style.FILL);
        build();
    }

    private void build() {
        switch (kind) {
            case BACK:
                stroke.moveTo(11.5f, 5.5f); stroke.lineTo(5f, 12f); stroke.lineTo(11.5f, 18.5f);
                stroke.moveTo(5.5f, 12f); stroke.lineTo(19.5f, 12f);
                break;
            case PREVIOUS:
            case NEXT: {
                boolean prev = kind == PREVIOUS;
                float edge = prev ? 5.5f : 18.5f;
                stroke.moveTo(edge, 5.5f); stroke.lineTo(edge, 18.5f);
                fill.moveTo(prev ? 17.8f : 6.2f, 5.8f);
                fill.lineTo(prev ? 8.2f : 15.8f, 12f);
                fill.lineTo(prev ? 17.8f : 6.2f, 18.2f);
                fill.close();
                break;
            }
            case SETTINGS:
                stroke.moveTo(4f, 5.5f); stroke.lineTo(19f, 5.5f);
                stroke.moveTo(4f, 11.5f); stroke.lineTo(12f, 11.5f);
                stroke.moveTo(4f, 17.5f); stroke.lineTo(9f, 17.5f);
                fill.addCircle(2.2f, 5.5f, 1f, Path.Direction.CW);
                fill.addCircle(2.2f, 11.5f, 1f, Path.Direction.CW);
                fill.addCircle(2.2f, 17.5f, 1f, Path.Direction.CW);
                stroke.addCircle(17f, 16f, 4.2f, Path.Direction.CW);
                stroke.addCircle(17f, 16f, 1.3f, Path.Direction.CW);
                break;
            case DANMAKU:
                // 圆润对话弹幕气泡 + 内嵌两行弹幕条
                stroke.addRoundRect(new RectF(3f, 4.5f, 21f, 17.5f), 3.2f, 3.2f, Path.Direction.CW);
                stroke.moveTo(7.5f, 17.5f); stroke.lineTo(6.5f, 20.8f); stroke.lineTo(11f, 17.5f);
                stroke.moveTo(6.8f, 9f); stroke.lineTo(11.5f, 9f);
                stroke.moveTo(14.5f, 9f); stroke.lineTo(17.4f, 9f);
                stroke.moveTo(6.8f, 13f); stroke.lineTo(9.4f, 13f);
                stroke.moveTo(12.2f, 13f); stroke.lineTo(17.4f, 13f);
                break;
            case QUEUE:
                // 清晰剧集队列 + 播放角标
                stroke.moveTo(4f, 6.2f); stroke.lineTo(18f, 6.2f);
                stroke.moveTo(4f, 12f); stroke.lineTo(18f, 12f);
                stroke.moveTo(4f, 17.8f); stroke.lineTo(12f, 17.8f);
                fill.moveTo(15.5f, 14.5f); fill.lineTo(21f, 17.8f); fill.lineTo(15.5f, 21.1f); fill.close();
                break;
            case PLAY:
                fill.moveTo(7.5f, 5f);
                fill.lineTo(19f, 12f);
                fill.lineTo(7.5f, 19f);
                fill.close();
                break;
            case PAUSE:
                break;
            case REWIND:
                fill.moveTo(11.4f, 6f);
                fill.lineTo(11.4f, 18f);
                fill.lineTo(4.6f, 12f);
                fill.close();
                fill.moveTo(19f, 6f);
                fill.lineTo(19f, 18f);
                fill.lineTo(12.2f, 12f);
                fill.close();
                break;
            case FORWARD:
                fill.moveTo(12.6f, 6f);
                fill.lineTo(12.6f, 18f);
                fill.lineTo(19.4f, 12f);
                fill.close();
                fill.moveTo(5f, 6f);
                fill.lineTo(5f, 18f);
                fill.lineTo(11.8f, 12f);
                fill.close();
                break;
            case CAMERA:
                stroke.addRoundRect(new RectF(3.5f, 7f, 20.5f, 18.5f), 3f, 3f, Path.Direction.CW);
                stroke.addCircle(12f, 12.7f, 3.4f, Path.Direction.CW);
                stroke.moveTo(8.5f, 7f);
                stroke.lineTo(9.7f, 4.8f);
                stroke.lineTo(14.3f, 4.8f);
                stroke.lineTo(15.5f, 7f);
                break;
            case LOCK:
                stroke.addRoundRect(new RectF(5.5f, 10.5f, 18.5f, 20f), 3f, 3f, Path.Direction.CW);
                stroke.moveTo(8.6f, 10.5f);
                stroke.lineTo(8.6f, 8.1f);
                stroke.cubicTo(8.6f, 4.4f, 15.4f, 4.4f, 15.4f, 8.1f);
                stroke.lineTo(15.4f, 10.5f);
                break;
            case UNLOCK:
                stroke.addRoundRect(new RectF(5.5f, 10.5f, 18.5f, 20f), 3f, 3f, Path.Direction.CW);
                stroke.moveTo(8.6f, 10.5f);
                stroke.lineTo(8.6f, 8.1f);
                stroke.cubicTo(8.6f, 4.4f, 13.4f, 4.2f, 14.6f, 7.4f);
                break;
            case SUBTITLE:
                // 圆角字幕框 + 两个标准 C 弧线，代替硬邦邦的直角方框
                stroke.addRoundRect(new RectF(3f, 4.8f, 21f, 19.2f), 3.2f, 3.2f, Path.Direction.CW);
                stroke.addArc(new RectF(6.3f, 8.5f, 11.1f, 15.5f), 45f, 270f);
                stroke.addArc(new RectF(13.0f, 8.5f, 17.8f, 15.5f), 45f, 270f);
                break;
            case AUDIO:
                // 双音符（两个实心音符头 + 倾斜横梁），比干瘪单折线饱满耐看
                stroke.moveTo(9.5f, 17.2f); stroke.lineTo(9.5f, 6.2f);
                stroke.lineTo(18.5f, 4.6f); stroke.lineTo(18.5f, 15.6f);
                fill.addCircle(7.2f, 17.5f, 2.5f, Path.Direction.CW);
                fill.addCircle(16.2f, 16.0f, 2.5f, Path.Direction.CW);
                break;
            case SPEED:
                stroke.moveTo(5f, 8f); stroke.lineTo(19f, 8f);
                stroke.moveTo(5f, 16f); stroke.lineTo(19f, 16f);
                stroke.addCircle(9.5f, 8f, 2.1f, Path.Direction.CW);
                stroke.addCircle(15.5f, 16f, 2.1f, Path.Direction.CW);
                break;
            case FULLSCREEN:
                stroke.moveTo(4.5f, 9f); stroke.lineTo(4.5f, 4.5f); stroke.lineTo(9f, 4.5f);
                stroke.moveTo(15f, 4.5f); stroke.lineTo(19.5f, 4.5f); stroke.lineTo(19.5f, 9f);
                stroke.moveTo(19.5f, 15f); stroke.lineTo(19.5f, 19.5f); stroke.lineTo(15f, 19.5f);
                stroke.moveTo(9f, 19.5f); stroke.lineTo(4.5f, 19.5f); stroke.lineTo(4.5f, 15f);
                break;
            case MORE:
                break;
            case FILM:
                // 影片胶片：圆角外壳 + 两个片孔，用于详情页「版本」选择
                stroke.addRoundRect(new RectF(3f, 5f, 21f, 19f), 2.6f, 2.6f, Path.Direction.CW);
                stroke.addRoundRect(new RectF(6.2f, 7.6f, 17.8f, 16.4f), 1.4f, 1.4f, Path.Direction.CW);
                fill.addCircle(4.9f, 8.4f, 0.85f, Path.Direction.CW);
                fill.addCircle(4.9f, 15.6f, 0.85f, Path.Direction.CW);
                fill.addCircle(19.1f, 8.4f, 0.85f, Path.Direction.CW);
                fill.addCircle(19.1f, 15.6f, 0.85f, Path.Direction.CW);
                break;
            case CROP:
                // 简洁圆润的画面比例/裁剪框：外圆角矩形 + 对角比例角标，始终保持纯白线条风格
                stroke.addRoundRect(new RectF(3.5f, 5.2f, 20.5f, 18.8f), 2.8f, 2.8f, Path.Direction.CW);
                stroke.moveTo(6.8f, 11.2f); stroke.lineTo(6.8f, 8.5f); stroke.lineTo(9.5f, 8.5f);
                stroke.moveTo(17.2f, 12.8f); stroke.lineTo(17.2f, 15.5f); stroke.lineTo(14.5f, 15.5f);
                break;
            case PIP:
                stroke.addRoundRect(new RectF(3.5f, 5.5f, 20.5f, 18.5f), 2.8f, 2.8f, Path.Direction.CW);
                fill.addRoundRect(new RectF(11.6f, 10.8f, 18.4f, 16.2f), 1.6f, 1.6f, Path.Direction.CW);
                break;
        }
    }

    @Override public void draw(Canvas canvas) {
        int save = canvas.save();
        canvas.translate(getBounds().left, getBounds().top);
        canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        switch (kind) {
            case PAUSE:
                canvas.drawRoundRect(new RectF(7.2f, 5.2f, 10.5f, 18.8f), 1.5f, 1.5f, solid);
                canvas.drawRoundRect(new RectF(13.5f, 5.2f, 16.8f, 18.8f), 1.5f, 1.5f, solid);
                break;
            case MORE:
                canvas.drawCircle(12f, 5.5f, 1.65f, solid);
                canvas.drawCircle(12f, 12f, 1.65f, solid);
                canvas.drawCircle(12f, 18.5f, 1.65f, solid);
                break;
            case PLAY:
                canvas.drawPath(fill, solid);
                break;
            default:
                canvas.drawPath(stroke, ink);
                if (kind == REWIND || kind == FORWARD || kind == PREVIOUS || kind == NEXT
                        || kind == QUEUE || kind == SETTINGS || kind == AUDIO || kind == PIP
                        || kind == FILM) {
                    canvas.drawPath(fill, solid);
                }
                break;
        }
        canvas.restoreToCount(save);
    }

    @Override public void setAlpha(int alpha) {
        ink.setAlpha(alpha);
        solid.setAlpha(alpha);
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) {
        ink.setColorFilter(filter);
        solid.setColorFilter(filter);
        invalidateSelf();
    }

    boolean setViewportDp(float size) {
        int px = Math.max(1, Ui.dp(context, size));
        if (px == intrinsicPx) return false;
        intrinsicPx = px;
        invalidateSelf();
        return true;
    }

    @Override public int getIntrinsicWidth() { return intrinsicPx; }
    @Override public int getIntrinsicHeight() { return intrinsicPx; }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
