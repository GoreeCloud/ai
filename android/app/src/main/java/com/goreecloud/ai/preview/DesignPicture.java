package com.goreecloud.ai.preview;
import android.graphics.*;
final class DesignPicture {
    static byte[] barn(String words) {
        Bitmap b = Bitmap.createBitmap(1344, 768, Bitmap.Config.ARGB_8888); Canvas c = new Canvas(b); Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean night = words.contains("night");
        p.setShader(new LinearGradient(0, 0, 0, 540, night ? 0xFF16243F : 0xFF9CC7DC, night ? 0xFF41557A : 0xFFF6E3C0, Shader.TileMode.CLAMP)); c.drawRect(0, 0, 1344, 768, p); p.setShader(null);
        p.setColor(night ? 0xFFF3EBCB : 0xFFFFF4D2); c.drawCircle(1080, 170, 62, p);
        p.setColor(night ? 0xFF2C4A3A : 0xFF7FA06A); c.drawOval(-300, 470, 900, 1000, p); p.setColor(night ? 0xFF223B2E : 0xFF5F8656); c.drawOval(500, 500, 1800, 1100, p);
        p.setColor(0xFFA63A2B); c.drawRect(420, 340, 760, 590, p); Path roof = new Path(); roof.moveTo(390, 350); roof.lineTo(470, 240); roof.lineTo(590, 180); roof.lineTo(710, 240); roof.lineTo(790, 350); roof.close(); p.setColor(0xFF4A3A35); c.drawPath(roof, p);
        p.setColor(0xFFF2ECE2); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(9); c.drawRect(530, 430, 650, 590, p); c.drawLine(530, 430, 650, 590, p); c.drawLine(650, 430, 530, 590, p);
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 100, o); return o.toByteArray();
    }
}
