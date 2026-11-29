package com.dsh.unzip;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.sevenz.SevenZMethod;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.compress.utils.IOUtils;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** 压缩解压引擎：只依赖文件，不依赖界面。 */
public final class Engine {

    public static final int FMT_ZIP = 0;
    public static final int FMT_7Z = 1;
    public static final int FMT_TAR = 2;

    public interface Cb {
        void progress(int percent, String current);
        boolean cancelled();
    }

    public static class Cancelled extends Exception {
        Cancelled() {
            super("已取消");
        }
    }

    private Engine() {
    }

    // ---------------- 公共入口 ----------------

    public static String[] formatNames() {
        return new String[]{"zip", "7z", "tar"};
    }

    public static long totalSize(List<File> files) {
        long n = 0;
        for (File f : files) {
            n += f.length();
        }
        return n;
    }

    public static void compress(List<File> src, File out, int format, int level, Cb cb) throws Exception {
        checkCancel(cb);
        switch (format) {
            case FMT_7Z:
                compress7z(src, out, cb);
                break;
            case FMT_TAR:
                compressTar(src, out, cb);
                break;
            default:
                compressZip(src, out, level, cb);
        }
        if (cb != null) {
            cb.progress(100, out.getName());
        }
    }

    /** 解压到 destDir，自动按后缀分派。 */
    public static void extract(File archive, File destDir, String encoding, String password, Cb cb)
            throws Exception {
        destDir.mkdirs();
        String n = archive.getName().toLowerCase(Locale.US);
        if (n.endsWith(".zip") || n.endsWith(".zipx")) {
            extractZip(archive, destDir, encoding, password, cb);
        } else if (n.endsWith(".7z")) {
            extract7z(archive, destDir, password, cb);
        } else if (n.endsWith(".tar")) {
            extractTar(archive, destDir, cb);
        } else if (n.endsWith(".tar.gz") || n.endsWith(".tgz")) {
            extractTarStream(new GzipCompressorInputStream(
                    new BufferedInputStream(new FileInputStream(archive))), destDir, cb);
        } else if (n.endsWith(".tar.bz2") || n.endsWith(".tbz2") || n.endsWith(".tbz")) {
            extractTarStream(new BZip2CompressorInputStream(
                    new BufferedInputStream(new FileInputStream(archive))), destDir, cb);
        } else if (n.endsWith(".tar.xz") || n.endsWith(".txz")) {
            extractTarStream(new XZCompressorInputStream(
                    new BufferedInputStream(new FileInputStream(archive))), destDir, cb);
        } else if (n.endsWith(".gz")) {
            extractSingle(new GzipCompressorInputStream(
                    new BufferedInputStream(new FileInputStream(archive))), destDir, stripExt(archive, 3), cb);
        } else if (n.endsWith(".bz2")) {
            extractSingle(new BZip2CompressorInputStream(
                    new BufferedInputStream(new FileInputStream(archive))), destDir, stripExt(archive, 4), cb);
        } else if (n.endsWith(".xz")) {
            extractSingle(new XZCompressorInputStream(
                    new BufferedInputStream(new FileInputStream(archive))), destDir, stripExt(archive, 3), cb);
        } else if (n.endsWith(".rar")) {
            extractRar(archive, destDir, password, cb);
        } else {
            throw new Exception("这个格式暂时不支持解压");
        }
        if (cb != null) {
            cb.progress(100, archive.getName());
        }
    }


    /** 带密码、编码、分卷的高级压缩。7z/tar 暂不支持密码与分卷。 */
    public static void compressAdvanced(List<File> src, File out, int format, int level,
                                        String password, long splitBytes, String encoding, Cb cb)
            throws Exception {
        if (format != FMT_ZIP) {
            compress(src, out, format, level, cb);
            return;
        }
        boolean hasPassword = password != null && !password.isEmpty();
        if (splitBytes > 0 && !hasPassword) {
            net.lingala.zip4j.ZipFile zf = new net.lingala.zip4j.ZipFile(out);
            net.lingala.zip4j.model.ZipParameters params = new net.lingala.zip4j.model.ZipParameters();
            params.setCompressionMethod(net.lingala.zip4j.model.enums.CompressionMethod.DEFLATE);
            params.setCompressionLevel(level >= 9
                    ? net.lingala.zip4j.model.enums.CompressionLevel.MAXIMUM
                    : level >= 5
                    ? net.lingala.zip4j.model.enums.CompressionLevel.NORMAL
                    : net.lingala.zip4j.model.enums.CompressionLevel.FASTEST);
            zf.createSplitZipFile(src, params, true, splitBytes);
            if (cb != null) {
                cb.progress(100, out.getName());
            }
            return;
        }
        net.lingala.zip4j.io.outputstream.ZipOutputStream zos =
                new net.lingala.zip4j.io.outputstream.ZipOutputStream(
                        new java.io.FileOutputStream(out),
                        hasPassword ? password.toCharArray() : null,
                        java.nio.charset.Charset.forName(
                                encoding == null || encoding.isEmpty() ? "UTF-8" : encoding));
        long total = totalSize(src);
        int[] done = new int[]{0};
        byte[] buf = new byte[64 * 1024];
        try {
            for (File root : src) {
                if (root.isDirectory()) {
                    for (File f : walk(root)) {
                        String rel = root.getParentFile().toURI()
                                .relativize(f.toURI()).getPath();
                        net.lingala.zip4j.model.ZipParameters params =
                                new net.lingala.zip4j.model.ZipParameters();
                        params.setFileNameInZip(rel);
                        if (hasPassword) {
                            params.setEncryptFiles(true);
                            params.setEncryptionMethod(
                                    net.lingala.zip4j.model.enums.EncryptionMethod.AES);
                        }
                        zos.putNextEntry(params);
                        java.io.FileInputStream in = new java.io.FileInputStream(f);
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            zos.write(buf, 0, n);
                            done[0] += n;
                            if (cb != null && total > 0) {
                                cb.progress((int) (done[0] * 100 / total), f.getName());
                            }
                        }
                        in.close();
                        zos.closeEntry();
                    }
                } else {
                    net.lingala.zip4j.model.ZipParameters params =
                            new net.lingala.zip4j.model.ZipParameters();
                    params.setFileNameInZip(root.getName());
                    if (hasPassword) {
                        params.setEncryptFiles(true);
                        params.setEncryptionMethod(
                                net.lingala.zip4j.model.enums.EncryptionMethod.AES);
                    }
                    zos.putNextEntry(params);
                    java.io.FileInputStream in = new java.io.FileInputStream(root);
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        zos.write(buf, 0, n);
                        done[0] += n;
                        if (cb != null && total > 0) {
                            cb.progress((int) (done[0] * 100 / total), root.getName());
                        }
                    }
                    in.close();
                    zos.closeEntry();
                }
            }
        } finally {
            zos.close();
        }
        if (cb != null) {
            cb.progress(100, out.getName());
        }
    }

    private static List<File> walk(File dir) {
        List<File> out = new ArrayList<>();
        File[] kids = dir.listFiles();
        if (kids == null) {
            return out;
        }
        for (File f : kids) {
            if (f.isDirectory()) {
                out.addAll(walk(f));
            } else {
                out.add(f);
            }
        }
        return out;
    }


    /** 自动识别分卷（7z/zip 的 .001、zip 的 .z01、rar 的 partN），先合并再解压。 */
    public static void extractAuto(File archive, File destDir, String encoding,
                                   String password, Cb cb) throws Exception {
        File target = resolveVolumeSet(archive);
        try {
            extract(target, destDir, encoding, password, cb);
        } finally {
            if (!target.equals(archive) && target.getName().startsWith(".dsh_vol_")) {
                target.delete();
            }
        }
    }

    /** 列出内容时同样支持分卷。 */
    public static java.util.List<String> listAuto(File archive, String password) throws Exception {
        File target = resolveVolumeSet(archive);
        try {
            return list(target, password);
        } finally {
            if (!target.equals(archive) && target.getName().startsWith(".dsh_vol_")) {
                target.delete();
            }
        }
    }

    private static File resolveVolumeSet(File archive) throws Exception {
        String name = archive.getName().toLowerCase(Locale.US);
        File dir = archive.getParentFile();
        // .z01 -> 找同目录 .zip
        if (name.matches(".*\\.z\\d{2}$")) {
            File zip = new File(dir, archive.getName().substring(0, archive.getName().length() - 4) + ".zip");
            if (zip.isFile()) {
                return zip;
            }
        }
        // .part1.rar -> 交给 junrar 多卷
        if (name.matches(".*\\.part\\d+\\.rar$")) {
            String base = archive.getName().replaceAll("(?i)\\.part\\d+\\.rar$", "");
            File first = new File(dir, base + ".part1.rar");
            return first.isFile() ? first : archive;
        }
        // .7z.001 / .zip.001 -> 合并
        if (name.matches(".*\\.(7z|zip)\\.\\d{3}$")) {
            String base = archive.getName().replaceAll("(?i)\\.\\d{3}$", "");
            File temp = new File(dir, ".dsh_vol_" + base + ".tmp");
            java.io.OutputStream out = new java.io.BufferedOutputStream(
                    new java.io.FileOutputStream(temp));
            byte[] buf = new byte[256 * 1024];
            try {
                for (int i = 1; i < 1000; i++) {
                    File part = new File(dir, base + "." + String.format(Locale.US, "%03d", i));
                    if (!part.isFile()) {
                        break;
                    }
                    java.io.InputStream in = new java.io.BufferedInputStream(
                            new java.io.FileInputStream(part));
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    in.close();
                }
            } finally {
                out.close();
            }
            return temp;
        }
        return archive;
    }

    /** 只读取压缩包内文件名，供界面预览用。 */
    public static List<String> list(File archive, String password) throws Exception {
        String n = archive.getName().toLowerCase(Locale.US);
        List<String> out = new ArrayList<>();
        if (n.endsWith(".zip")) {
            ZipFile zf = new ZipFile(archive);
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements() && out.size() < 500) {
                out.add(en.nextElement().getName());
            }
            zf.close();
        } else if (n.endsWith(".7z")) {
            SevenZFile f = password == null || password.isEmpty()
                    ? new SevenZFile(archive) : new SevenZFile(archive, password.toCharArray());
            SevenZArchiveEntry e;
            while ((e = f.getNextEntry()) != null && out.size() < 500) {
                out.add(e.getName());
            }
            f.close();
        } else if (n.endsWith(".tar")) {
            TarArchiveInputStream in = new TarArchiveInputStream(new FileInputStream(archive));
            TarArchiveEntry e;
            while ((e = in.getNextTarEntry()) != null && out.size() < 500) {
                out.add(e.getName());
            }
            in.close();
        } else {
            throw new Exception("这个格式的预览下一版再支持");
        }
        return out;
    }

    // ---------------- 压缩 ----------------

    private static void compressZip(List<File> src, File out, int level, Cb cb) throws Exception {
        ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)));
        try {
            zos.setLevel(Math.max(0, Math.min(9, level)));
            int[] done = {0};
            int total = countFiles(src);
            for (File f : src) {
                addZipEntry(zos, f, f.getName(), done, total, cb);
            }
        } finally {
            zos.close();
        }
    }

    private static void addZipEntry(ZipOutputStream zos, File f, String name, int[] done, int total, Cb cb)
            throws Exception {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids == null || kids.length == 0) {
                zos.putNextEntry(new ZipEntry(name + "/"));
                zos.closeEntry();
            } else {
                for (File k : kids) {
                    addZipEntry(zos, k, name + "/" + k.getName(), done, total, cb);
                }
            }
            return;
        }
        checkCancel(cb);
        zos.putNextEntry(new ZipEntry(name));
        copyFile(f, zos);
        zos.closeEntry();
        done[0]++;
        report(cb, done[0], total, name);
    }

    private static void compress7z(List<File> src, File out, Cb cb) throws Exception {
        SevenZOutputFile szf = new SevenZOutputFile(out);
        try {
            szf.setContentCompression(SevenZMethod.LZMA2);
            int[] done = {0};
            int total = countFiles(src);
            for (File f : src) {
                add7zEntry(szf, f, f.getName(), done, total, cb);
            }
        } finally {
            szf.close();
        }
    }

    private static void add7zEntry(SevenZOutputFile szf, File f, String name, int[] done, int total, Cb cb)
            throws Exception {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    add7zEntry(szf, k, name + "/" + k.getName(), done, total, cb);
                }
            }
            return;
        }
        checkCancel(cb);
        SevenZArchiveEntry e = szf.createArchiveEntry(f, name);
        szf.putArchiveEntry(e);
        InputStream in = new BufferedInputStream(new FileInputStream(f));
        szf.write(in);
        in.close();
        szf.closeArchiveEntry();
        done[0]++;
        report(cb, done[0], total, name);
    }

    private static void compressTar(List<File> src, File out, Cb cb) throws Exception {
        TarArchiveOutputStream tos = new TarArchiveOutputStream(
                new BufferedOutputStream(new FileOutputStream(out)));
        tos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
        try {
            int[] done = {0};
            int total = countFiles(src);
            for (File f : src) {
                addTarEntry(tos, f, f.getName(), done, total, cb);
            }
        } finally {
            tos.close();
        }
    }

    private static void addTarEntry(TarArchiveOutputStream tos, File f, String name, int[] done, int total, Cb cb)
            throws Exception {
        if (f.isDirectory()) {
            tos.putArchiveEntry(new TarArchiveEntry(f, name + "/"));
            tos.closeArchiveEntry();
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    addTarEntry(tos, k, name + "/" + k.getName(), done, total, cb);
                }
            }
            return;
        }
        checkCancel(cb);
        TarArchiveEntry e = new TarArchiveEntry(f, name);
        tos.putArchiveEntry(e);
        copyFile(f, tos);
        tos.closeArchiveEntry();
        done[0]++;
        report(cb, done[0], total, name);
    }

    // ---------------- 解压 ----------------

    private static void extractZip(File archive, File dest, String encoding, String password, Cb cb)
            throws Exception {
        net.lingala.zip4j.ZipFile probe = null;
        try {
            probe = new net.lingala.zip4j.ZipFile(archive);
            if (probe.isEncrypted()) {
                if (password == null || password.isEmpty()) {
                    throw new Exception("这个压缩包需要密码");
                }
                probe.setPassword(password.toCharArray());
                probe.extractAll(dest.getAbsolutePath());
                return;
            }
        } finally {
            probe = null;
        }
        ZipFile zf = openZip(archive, encoding);
        try {
            int total = zf.size();
            int done = 0;
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                checkCancel(cb);
                ZipEntry e = en.nextElement();
                File target = safeTarget(dest, e.getName());
                if (e.isDirectory()) {
                    target.mkdirs();
                } else {
                    target.getParentFile().mkdirs();
                    InputStream in = zf.getInputStream(e);
                    OutputStream os = new BufferedOutputStream(new FileOutputStream(target));
                    copyStream(in, os);
                    in.close();
                    os.close();
                    if (e.getTime() > 0) {
                        target.setLastModified(e.getTime());
                    }
                }
                done++;
                report(cb, done, total, e.getName());
            }
        } finally {
            zf.close();
        }
    }

    private static ZipFile openZip(File archive, String encoding) throws Exception {
        if ("gbk".equals(encoding)) {
            return new ZipFile(archive, Charset.forName("GBK"));
        }
        if ("utf-8".equals(encoding)) {
            return new ZipFile(archive, Charset.forName("UTF-8"));
        }
        // 自动：先按 UTF-8 读，出现替换字符再按 GBK 重读
        ZipFile zf = new ZipFile(archive);
        boolean garbled = false;
        Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            String n = en.nextElement().getName();
            if (n.indexOf('\uFFFD') >= 0) {
                garbled = true;
                break;
            }
        }
        if (!garbled) {
            return zf;
        }
        zf.close();
        return new ZipFile(archive, Charset.forName("GBK"));
    }

    private static void extract7z(File archive, File dest, String password, Cb cb) throws Exception {
        SevenZFile f = password == null || password.isEmpty()
                ? new SevenZFile(archive) : new SevenZFile(archive, password.toCharArray());
        try {
            int total = 0;
            for (SevenZArchiveEntry ignored : f.getEntries()) {
                total++;
            }
            int done = 0;
            SevenZArchiveEntry e;
            while ((e = f.getNextEntry()) != null) {
                checkCancel(cb);
                File target = safeTarget(dest, e.getName());
                if (e.isDirectory()) {
                    target.mkdirs();
                } else {
                    target.getParentFile().mkdirs();
                    OutputStream os = new BufferedOutputStream(new FileOutputStream(target));
                    byte[] buf = new byte[128 * 1024];
                    int n;
                    while ((n = f.read(buf, 0, buf.length)) > 0) {
                        os.write(buf, 0, n);
                    }
                    os.close();
                }
                done++;
                report(cb, done, total, e.getName());
            }
        } finally {
            f.close();
        }
    }

    private static void extractTar(File archive, File dest, Cb cb) throws Exception {
        extractTarStream(new FileInputStream(archive), dest, cb);
    }

    private static void extractTarStream(InputStream raw, File dest, Cb cb) throws Exception {
        TarArchiveInputStream in = new TarArchiveInputStream(raw);
        try {
            TarArchiveEntry e;
            int done = 0;
            while ((e = in.getNextTarEntry()) != null) {
                checkCancel(cb);
                File target = safeTarget(dest, e.getName());
                if (e.isDirectory()) {
                    target.mkdirs();
                } else {
                    target.getParentFile().mkdirs();
                    OutputStream os = new BufferedOutputStream(new FileOutputStream(target));
                    IOUtils.copy(in, os);
                    os.close();
                }
                done++;
                report(cb, done, Math.max(done, 100), e.getName());
            }
        } finally {
            in.close();
        }
    }

    private static void extractSingle(InputStream raw, File dest, String name, Cb cb) throws Exception {
        dest.mkdirs();
        File target = safeTarget(dest, name);
        target.getParentFile().mkdirs();
        OutputStream os = new BufferedOutputStream(new FileOutputStream(target));
        copyStream(raw, os);
        raw.close();
        os.close();
        report(cb, 1, 1, name);
    }

    private static void extractRar(File archive, File dest, String password, Cb cb) throws Exception {
        com.github.junrar.Archive a = new com.github.junrar.Archive(new FileInputStream(archive));
        try {
            if (a.isEncrypted()) {
                throw new Exception("加密的 RAR 暂不支持");
            }
            com.github.junrar.rarfile.FileHeader h;
            int done = 0;
            while ((h = a.nextFileHeader()) != null) {
                checkCancel(cb);
                String name = h.getFileNameString();
                File target = safeTarget(dest, name);
                if (h.isDirectory()) {
                    target.mkdirs();
                } else {
                    target.getParentFile().mkdirs();
                    OutputStream os = new BufferedOutputStream(new FileOutputStream(target));
                    a.extractFile(h, os);
                    os.close();
                }
                done++;
                report(cb, done, Math.max(done, 100), name);
            }
        } finally {
            a.close();
        }
    }

    // ---------------- 工具 ----------------

    private static File safeTarget(File dest, String name) throws Exception {
        String clean = name.replace('\\', '/');
        while (clean.startsWith("/")) {
            clean = clean.substring(1);
        }
        File target = new File(dest, clean);
        if (!target.getCanonicalPath().startsWith(dest.getCanonicalPath())) {
            throw new Exception("压缩包里有非法路径：" + name);
        }
        return target;
    }

    private static void copyFile(File f, OutputStream os) throws Exception {
        InputStream in = new BufferedInputStream(new FileInputStream(f));
        copyStream(in, os);
        in.close();
    }

    private static void copyStream(InputStream in, OutputStream os) throws Exception {
        byte[] buf = new byte[128 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            os.write(buf, 0, n);
        }
        os.flush();
    }

    private static int countFiles(List<File> files) {
        int n = 0;
        for (File f : files) {
            if (f.isDirectory()) {
                File[] kids = f.listFiles();
                if (kids != null) {
                    n += countFiles(java.util.Arrays.asList(kids));
                }
            } else {
                n++;
            }
        }
        return Math.max(1, n);
    }

    private static void report(Cb cb, int done, int total, String name) {
        if (cb == null) {
            return;
        }
        int p = total <= 0 ? 0 : (int) (done * 100L / total);
        cb.progress(Math.max(0, Math.min(99, p)), name);
    }

    private static void checkCancel(Cb cb) throws Cancelled {
        if (cb != null && cb.cancelled()) {
            throw new Cancelled();
        }
    }

    private static String stripExt(File f, int len) {
        String n = f.getName();
        return n.length() > len ? n.substring(0, n.length() - len) : n + ".out";
    }
}
