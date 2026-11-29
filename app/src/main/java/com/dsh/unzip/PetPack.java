package com.dsh.unzip;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 宠物包：读 pack.json，提供动画与帧序列。 */
final class PetPack {

    static final class Anim {
        String name;
        String sheet;
        int frameW;
        int frameH;
        int cols;
        boolean loop;
        final List<int[]> frames = new ArrayList<>(); // {cell, ms}

        int cellCount() {
            int max = 0;
            for (int[] f : frames) {
                max = Math.max(max, f[0]);
            }
            return max + 1;
        }
    }

    String id = "pet";
    String name = "桌宠";
    int canvasW = 160;
    int canvasH = 160;
    long sleepAfterMs = 45000;
    final Map<String, Anim> anims = new LinkedHashMap<>();

    static PetPack load(File dir) throws Exception {
        File f = new File(dir, "pack.json");
        if (!f.isFile()) {
            throw new Exception("缺少 pack.json");
        }
        String json = read(f);
        JSONObject root = new JSONObject(json);
        PetPack p = new PetPack();
        p.id = root.optString("id", "pet");
        p.name = root.optString("name", "桌宠");
        JSONObject canvas = root.optJSONObject("canvas");
        if (canvas != null) {
            p.canvasW = canvas.optInt("w", 160);
            p.canvasH = canvas.optInt("h", 160);
        }
        JSONObject sleep = root.optJSONObject("sleep");
        if (sleep != null) {
            p.sleepAfterMs = sleep.optLong("afterMs", 45000);
        }
        JSONObject anims = root.optJSONObject("animations");
        if (anims == null) {
            throw new Exception("没有 animations");
        }
        java.util.Iterator<String> keys = anims.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONObject a = anims.optJSONObject(key);
            if (a == null) {
                continue;
            }
            Anim anim = new Anim();
            anim.name = key;
            anim.sheet = a.optString("sheet", "");
            anim.frameW = a.optInt("frameW", p.canvasW);
            anim.frameH = a.optInt("frameH", p.canvasH);
            anim.cols = Math.max(1, a.optInt("cols", 1));
            anim.loop = a.optBoolean("loop", true);
            JSONArray frames = a.optJSONArray("frames");
            if (frames != null) {
                for (int i = 0; i < frames.length(); i++) {
                    JSONObject fr = frames.optJSONObject(i);
                    if (fr == null) {
                        continue;
                    }
                    anim.frames.add(new int[]{fr.optInt("i", 0), Math.max(16, fr.optInt("ms", 120))});
                }
            }
            if (!anim.frames.isEmpty() && !anim.sheet.isEmpty()) {
                p.anims.put(key, anim);
            }
        }
        if (p.anims.isEmpty()) {
            throw new Exception("没有可用动画");
        }
        return p;
    }

    /** 按前缀挑动画，例如 idle、type、done、err、sleep、move、think。 */
    Anim pick(String prefix) {
        for (Map.Entry<String, Anim> e : anims.entrySet()) {
            if (e.getKey().toLowerCase(java.util.Locale.US).startsWith(prefix)) {
                return e.getValue();
            }
        }
        return null;
    }

    Anim pickState(String state) {
        Anim a = null;
        if ("working".equals(state)) {
            a = pick("type");
            if (a == null) {
                a = pick("work");
            }
            if (a == null) {
                a = pick("think");
            }
        } else if ("done".equals(state)) {
            a = pick("done");
            if (a == null) {
                a = pick("happy");
            }
        } else if ("error".equals(state)) {
            a = pick("err");
        } else if ("sleep".equals(state)) {
            a = pick("sleep");
        } else if ("move".equals(state)) {
            a = pick("move");
        }
        if (a == null) {
            a = pick("idle");
        }
        if (a == null) {
            a = anims.values().iterator().next();
        }
        return a;
    }

    private static String read(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
