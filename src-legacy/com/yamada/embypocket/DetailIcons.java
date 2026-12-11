package com.yamada.embypocket;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 详情页专用统一 24dp 矢量图标：纤细一致的 1.75px 描边 + 圆角端点，避免图标撞款。
 * HEART(收藏) / CHECK(标记观看，圆环+对勾) / PERSON(演职员) / BELL(追更) / HEART_FILL(已收藏实心) / CHECK_FILL(已观看)
 */
final class DetailIcons extends Drawable {
    static final int HEART = 0, CHECK = 1, PERSON = 2, BELL = 3, HEART_FILL = 4, BELL_FILL = 5;
    private final int kind;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Path extra = new Path();

    DetailIcons(int kind, int color) {
        this.kind = kind;
        ink.setColor(color);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(1.75f);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);

        fill.setColor(color);
        fill.setStyle(Paint.Style.FILL);

        if (kind == HEART || kind == HEART_FILL) {
            // 均衡饱满的爱心轮廓
            path.moveTo(12f, 20.2f);
            path.cubicTo(11.6f, 19.9f, 3.4f, 14.5f, 3.4f, 8.7f);
            path.cubicTo(3.4f, 5.5f, 6.0f, 3.6f, 8.7f, 3.6f);
            path.cubicTo(10.4f, 3.6f, 11.5f, 4.5f, 12f, 5.5f);
            path.cubicTo(12.5f, 4.5f, 13.6f, 3.6f, 15.3f, 3.6f);
            path.cubicTo(18.0f, 3.6f, 20.6f, 5.5f, 20.6f, 8.7f);
            path.cubicTo(20.6f, 14.5f, 12.4f, 19.9f, 12f, 20.2f);
            path.close();
        } else if (kind == CHECK) {
            // 圆形对勾：和追更铃铛明确区分开，更有状态完成感
            path.addCircle(12f, 12f, 8.5f, Path.Direction.CW);
            path.moveTo(8.2f, 12.3f);
            path.lineTo(10.9f, 15.0f);
            path.lineTo(16.0f, 9.4f);
        } else if (kind == BELL || kind == BELL_FILL) {
            // 铃铛追更：顶部挂环 + 钟体 + 底部铃舌
            path.moveTo(18f, 8.5f);
            path.cubicTo(18f, 5.1f, 15.3f, 3.2f, 12f, 3.2f);
            path.cubicTo(8.7f, 3.2f, 6f, 5.1f, 6f, 8.5f);
            path.cubicTo(6f, 14.2f, 3.8f, 16.0f, 3.8f, 16.5f);
            path.lineTo(20.2f, 16.5f);
            path.cubicTo(20.2f, 16.0f, 18f, 14.2f, 18f, 8.5f);
            path.close();
            extra.moveTo(10.1f, 19.4f);
            extra.cubicTo(10.5f, 20.5f, 11.2f, 21.0f, 12f, 21.0f);
            extra.cubicTo(12.8f, 21.0f, 13.5f, 20.5f, 13.9f, 19.4f);
        } else {
            // 演职员头像
            path.addCircle(12f, 8.2f, 3.6f, Path.Direction.CW);
            path.moveTo(5.2f, 20.2f);
            path.cubicTo(5.2f, 15.8f, 18.8f, 15.8f, 18.8f, 20.2f);
        }
    }

    @Override public void draw(Canvas c) {
        int save = c.save();
        c.translate(getBounds().left, getBounds().top);
        c.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        if (kind == HEART_FILL || kind == BELL_FILL) {
            c.drawPath(path, fill);
            if (!extra.isEmpty()) c.drawPath(extra, ink);
        } else {
            c.drawPath(path, ink);
            if (!extra.isEmpty()) c.drawPath(extra, ink);
        }
        c.restoreToCount(save);
    }

    @Override public void setAlpha(int alpha) {
        ink.setAlpha(alpha);
        fill.setAlpha(alpha);
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) {
        ink.setColorFilter(filter);
        fill.setColorFilter(filter);
        invalidateSelf();
    }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
