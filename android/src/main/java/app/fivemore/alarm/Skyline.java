package app.fivemore.alarm;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/** A small illustrated train journey. Only decorative pixels live here; all text is native. */
final class Skyline extends View {
  private final boolean night;
  private final boolean compact;
  private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path path = new Path();
  private final int landscapeHeight;
  private LinearGradient sky;
  private RadialGradient glow;

  static LinearLayout panel(Theme t, LinearLayout parent, boolean compact) {
    FrameLayout frame = new FrameLayout(t.context);
    frame.setBackground(t.rounded(Theme.NAVY, compact ? 24 : 30));
    frame.setClipToOutline(true);
    frame.addView(new Skyline(t, compact), -1, -1);
    LinearLayout overlay = t.column();
    overlay.setPaddingRelative(
        t.dp(22), t.dp(20), t.dp(compact ? 90 : 20), t.dp(compact ? 20 : 122));
    frame.addView(overlay, -1, -2);
    t.add(parent, frame, 0);
    return overlay;
  }

  private Skyline(Theme t, boolean compact) {
    super(t.context);
    this.night = t.dark;
    this.compact = compact;
    landscapeHeight = t.dp(125);
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldW, int oldH) {
    // The top field stays quiet even when font scaling or longer dates push the art down.
    int start = Math.max(0, h - landscapeHeight);
    sky =
        compact
            ? new LinearGradient(0, 0, w, h, 0xff162641, 0xff344b71, Shader.TileMode.CLAMP)
            : new LinearGradient(
                0,
                0,
                0,
                Math.max(1, h),
                night
                    ? new int[] {0xff172744, 0xff344d76, 0xffbf8292, 0xffffae75}
                    : new int[] {0xffffead3, 0xffffcfaa, 0xffffa16f, 0xffffd99a},
                new float[] {0, Math.max(0.01f, (float) start / Math.max(1, h)), .84f, 1},
                Shader.TileMode.CLAMP);
    glow =
        new RadialGradient(
            279,
            37,
            88,
            night ? 0x7bffe9cc : 0xfffff7b4,
            night ? 0x00ffe9cc : 0x00fff7b4,
            Shader.TileMode.CLAMP);
  }

  private Paint color(int c) {
    brush.setColor(c);
    return brush;
  }

  private void star(Canvas c, float x, float y, float r) {
    c.drawOval(x - r, y - r * .18f, x + r, y + r * .18f, color(0xfffae2ca));
    c.drawOval(x - r * .18f, y - r, x + r * .18f, y + r, brush);
  }

  @Override
  protected void onDraw(Canvas c) {
    brush.setShader(sky);
    c.drawPaint(brush);
    brush.setShader(null);
    float scale = getWidth() / 360f;
    if (compact) {
      c.translate(getWidth(), getHeight() * .5f);
      float size = Math.min(scale, getHeight() / 130f);
      c.scale(size, size);
      c.drawCircle(-50, 0, 60, color(0x12ffd1a2));
      c.drawCircle(-50, 0, 46, color(0x20ffd1a2));
      c.drawCircle(-50, 0, 33, color(0x30ffd1a2));
      c.drawCircle(-50, 0, 23, color(Theme.PEACH));
      star(c, -87, -33, 4);
      star(c, -18, -19, 2.8f);
      star(c, -69, 34, 2);
      return;
    }
    c.translate(0, getHeight() - landscapeHeight);
    c.scale(scale, landscapeHeight / 125f);
    c.drawCircle(279, 37, 88, shaderGlow());
    brush.setShader(null);
    if (night) {
      star(c, 262, -106, 3);
      star(c, 323, -73, 4);
      star(c, 300, -27, 2.4f);
      star(c, 178, 21, 2.8f);
      for (int i = 0; i < 21; i++) {
        c.drawCircle(
            240 + i * 47 % 112, -132 + i * 29 % 141, i % 3 == 1 ? 1 : .55f, color(0xafffeada));
      }
      // Lit crescent above the station.
      path.rewind();
      path.moveTo(289, 4);
      path.cubicTo(265, 7, 261, 38, 281, 48);
      path.cubicTo(296, 56, 313, 46, 316, 34);
      path.cubicTo(295, 42, 278, 23, 289, 4);
      c.drawPath(path, color(0xffffe5ba));
    } else {
      c.drawCircle(279, 37, 58, color(0x30fff5ca));
      c.drawCircle(279, 37, 46, color(0x55fff2b9));
      c.drawCircle(279, 37, 35, color(0xfffff6c9));
      bird(c, 304, -64, 1);
      bird(c, 290, -55, .65f);
      bird(c, 314, -48, .55f);
    }
    // Horizontal, sunlit cloud streaks and a distant mountain range.
    for (int i = 0; i < 5; i++) {
      float x = (i * 93 + 27) % 310;
      float y = 17 + i * 7;
      c.drawRoundRect(x, y, x + 36 + i * 6, y + 2, 2, 2, color(night ? 0x37ffd6d9 : 0x6cfff8d4));
      c.drawRoundRect(x + 18, y - 3, x + 30, y - 2, 1, 1, brush);
    }
    path.rewind();
    path.moveTo(0, 43);
    path.cubicTo(44, 33, 54, 68, 92, 59);
    path.cubicTo(150, 42, 166, 70, 206, 65);
    path.cubicTo(275, 53, 264, 87, 360, 49);
    path.lineTo(360, 125);
    path.lineTo(0, 125);
    c.drawPath(path, color(night ? 0xff756185 : 0xffe58e78));
    for (int i = 0; i < 38; i++) {
      float x = i * 10, y = 51 + (i * 19 % 23);
      c.drawRect(x, y, x + 11, 115, color(night ? 0xff585576 : 0xffc5796f));
      c.drawRect(x + 3, y - 2, x + 9, y, brush);
    }
    int mid = night ? 0xff333e62 : 0xff965e63;
    tower(c, 61, 30, 16, mid);
    tower(c, 132, 46, 15, mid);
    tower(c, 152, 34, 20, mid);
    tower(c, 217, 39, 12, mid);
    tower(c, 235, 22, 17, mid);
    tower(c, 300, 48, 16, mid);
    tower(c, 338, 31, 25, mid);
    int near = night ? 0xff1f2d4b : 0xff4b455f;
    for (int i = 0; i < 17; i++) {
      float x = i * 23, y = 56 + (i * 17 % 25);
      tower(c, x, y, 21, near);
    }
    // Landmark spire, mast and stepped crown.
    tower(c, 319, 34, 17, near);
    c.drawRect(322, 27, 333, 35, brush);
    c.drawRect(325, 22, 330, 29, brush);
    c.drawRect(327, 8, 328, 24, brush);
    c.drawCircle(327.5f, 8, 1, color(0xffffdda5));
    // Bridge, guardrails and hanging lamps.
    int bridge = night ? 0xff10192e : 0xff222e46;
    c.drawRect(0, 100, 360, 108, color(bridge));
    c.drawRect(0, 97, 360, 98, brush);
    for (int x = 0; x < 360; x += 7) c.drawRect(x, 97, x + 1, 100, brush);
    for (int x = 36; x < 360; x += 89) {
      c.drawRect(x, 106, x + 11, 125, brush);
      c.drawRect(x - 4, 108, x + 15, 111, brush);
    }
    for (int x = 29; x < 360; x += 112) {
      c.drawRect(x, 63, x + 1.7f, 100, color(bridge));
      c.drawRoundRect(x, 62, x + 11, 64, 1, 1, brush);
      c.drawRect(x + 7, 64, x + 11, 66, color(0xffffdf9e));
    }
    train(c);
    // Low banks in the foreground give the viaduct a continuous silhouette.
    for (int i = 0; i < 26; i++) c.drawCircle(i * 15, 128, 7 + i * 23 % 7, color(bridge));
  }

  private Paint shaderGlow() {
    brush.setShader(glow);
    return brush;
  }

  private void bird(Canvas c, float x, float y, float size) {
    path.rewind();
    path.moveTo(x - size * 7, y);
    path.quadTo(x - size * 3, y - size, x, y + size * 2);
    path.quadTo(x + size * 2, y - size, x + size * 7, y);
    path.quadTo(x + size * 3, y + size, x, y + size * 4);
    path.close();
    c.drawPath(path, color(0xff714e50));
  }

  private void tower(Canvas c, float x, float y, float width, int fill) {
    c.drawRect(x, y, x + width, 125, color(fill));
    c.drawRect(x + width * .25f, y - 3, x + width * .72f, y, brush);
    for (float v = y + 4; v < 94; v += 6) {
      for (float u = x + 3; u < x + width - 2; u += 5) {
        if ((int) (u * 7 + v) % 9 < 3)
          c.drawRect(u, v, u + 2, v + 2.5f, color(night ? 0xefffd093 : 0x8bffbf8c));
      }
    }
    color(fill);
  }

  private void train(Canvas c) {
    // Streamlined cream carriages, coral waist stripe, dark glass and warm cabin lights.
    for (int x = -38; x <= 115; x += 76) {
      c.drawRect(x + 18, 72, x + 54, 76, color(0xff7f7080));
      c.drawRoundRect(x, 75, x + 75, 97, 3, 3, color(0xffffe6c4));
      c.drawRect(x, 89, x + 75, 93, color(0xfffa6748));
      c.drawRoundRect(x + 3, 78, x + 72, 87, 2, 2, color(Theme.NAVY));
      for (int u = x + 6; u < x + 69; u += 10)
        c.drawRoundRect(u, 79, u + 6, 86, 1, 1, color(0xffffbd73));
      for (int u = x + 14; u < x + 66; u += 41) {
        c.drawRect(u, 77, u + 10, 96, color(0xffe39268));
        c.drawRoundRect(u + 2, 79, u + 8, 88, 1, 1, color(Theme.NAVY));
        c.drawRect(u + 4.7f, 79, u + 5.5f, 96, color(0xffc36a51));
      }
    }
    path.rewind();
    path.moveTo(185, 75);
    path.lineTo(197, 75);
    path.cubicTo(211, 75, 211, 86, 224, 89);
    path.cubicTo(230, 91, 229, 97, 221, 97);
    path.lineTo(185, 97);
    c.drawPath(path, color(0xffffe6c4));
    path.rewind();
    path.moveTo(200, 78);
    path.cubicTo(209, 79, 209, 84, 217, 87);
    path.lineTo(205, 87);
    path.close();
    c.drawPath(path, color(Theme.NAVY));
    c.drawRect(184, 89, 218, 93, color(0xfffa6748));
    c.drawRoundRect(219, 90, 225, 93, 1.5f, 1.5f, color(0xfffffbe6));
    c.drawRect(0, 96, 219, 100, color(0xff202940));
  }
}
