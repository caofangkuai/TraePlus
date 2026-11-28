package com.cfks.traeplus;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** 轻量头像加载：内存缓存 + 圆形裁剪，不引入第三方图片库。 */
public final class AvatarLoader {

    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(48);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private AvatarLoader() {
    }

    public static void load(String url, ImageView iv) {
        if (url == null || url.isEmpty()) {
            iv.setTag(null);
            iv.setImageResource(R.drawable.ic_avatar_placeholder);
            return;
        }
        Bitmap cached = CACHE.get(url);
        if (cached != null) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageResource(R.drawable.ic_avatar_placeholder);
        iv.setTag(url);
        App.get().io().execute(() -> {
            Bitmap raw = download(url);
            if (raw == null) {
                return;
            }
            Bitmap circle = circle(raw);
            CACHE.put(url, circle);
            MAIN.post(() -> {
                if (url.equals(iv.getTag())) {
                    iv.setImageBitmap(circle);
                }
            });
        });
    }

    private static Bitmap download(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", "TraeTools/1.0");
            int code = conn.getResponseCode();
            if (code != 200) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 4 * 1024 * 1024) {
                        return null;
                    }
                    out.write(buf, 0, n);
                }
            }
            byte[] bytes = out.toByteArray();
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opt);
            int sample = 1;
            while (opt.outWidth / sample > 256 && opt.outHeight / sample > 256) {
                sample *= 2;
            }
            opt.inJustDecodeBounds = false;
            opt.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opt);
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static Bitmap circle(Bitmap src) {
        int size = 128;
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        BitmapShader shader = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        float scale = size / (float) Math.min(src.getWidth(), src.getHeight());
        Matrix m = new Matrix();
        m.setScale(scale, scale);
        m.postTranslate((size - src.getWidth() * scale) / 2f,
                (size - src.getHeight() * scale) / 2f);
        shader.setLocalMatrix(m);
        paint.setShader(shader);
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint);
        return out;
    }
}
