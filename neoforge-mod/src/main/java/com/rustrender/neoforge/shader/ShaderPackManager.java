package com.rustrender.neoforge.shader;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;

/**
 * Discovers, imports, reads, and parses external OptiFine/Iris-format shader packs
 * (.zip archives or folders inside <gameDir>/shaderpacks/).
 */
public final class ShaderPackManager {
    private static final Pattern DEFINE_OPT_PATTERN = Pattern.compile(
            "^\\s*(//)?\\s*#define\\s+([A-Z][A-Z0-9_]{2,})\\s*([^/\\r\\n]*?)(?://\\s*\\[(.*?)\\])?\\s*$");

    public record ShaderPackEntry(
            String name,
            Path path,
            boolean isZip,
            long sizeBytes,
            boolean hasShadersDir) {}

    public record ShaderOption(
            String key,
            boolean isBoolean,
            String defaultValue,
            List<String> allowedValues) {}

    public record LoadedPack(
            String name,
            Path path,
            boolean isZip,
            Map<String, String> files,
            Map<String, String> properties,
            Map<String, Map<String, String>> profiles,
            List<ShaderOption> options) {}

    private ShaderPackManager() {}

    public static Path getShaderPacksDir() {
        Minecraft mc = Minecraft.getInstance();
        Path base = (mc != null && mc.gameDirectory != null)
                ? mc.gameDirectory.toPath()
                : Path.of(".");
        Path dir = base.resolve("shaderpacks");
        try {
            Files.createDirectories(dir);
        } catch (IOException ignored) {}
        return dir;
    }

    public static void openShaderPacksFolder() {
        Util.getPlatform().openPath(getShaderPacksDir());
    }

    /**
     * Scans <gameDir>/shaderpacks/ for valid .zip archives and shader pack directories.
     */
    public static List<ShaderPackEntry> listShaderPacks() {
        Path dir = getShaderPacksDir();
        List<ShaderPackEntry> out = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.forEach(p -> {
                String fn = p.getFileName().toString();
                if (fn.startsWith(".")) return;
                try {
                    if (Files.isRegularFile(p) && fn.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                        long sz = Files.size(p);
                        out.add(new ShaderPackEntry(fn, p, true, sz, zipHasShaders(p)));
                    } else if (Files.isDirectory(p)) {
                        boolean hasShaders = Files.isDirectory(p.resolve("shaders"));
                        out.add(new ShaderPackEntry(fn, p, false, 0L, hasShaders));
                    }
                } catch (IOException ignored) {}
            });
        } catch (IOException e) {
            RustRenderNeoForgeMod.LOGGER.warn("[RustRender Shaders] Failed to list shaderpacks dir: {}", e.getMessage());
        }
        out.sort(Comparator.comparing(e -> e.name().toLowerCase(Locale.ROOT)));
        return out;
    }

    private static boolean zipHasShaders(Path zipPath) {
        try (ZipFile zf = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                String n = entries.nextElement().getName().replace('\\', '/').toLowerCase(Locale.ROOT);
                if (n.contains("shaders/") && (n.endsWith(".fsh") || n.endsWith(".vsh") || n.endsWith(".glsl"))) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * Imports a .zip file or directory into <gameDir>/shaderpacks/ and returns its installed name.
     */
    public static String importShaderPack(Path source) throws IOException {
        if (source == null || !Files.exists(source)) {
            throw new IOException("Shader pack file does not exist: " + source);
        }
        Path destDir = getShaderPacksDir();
        String name = source.getFileName().toString();
        Path target = destDir.resolve(name);
        if (Files.isDirectory(source)) {
            copyDirectory(source, target);
        } else {
            if (!name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                throw new IOException("Only .zip shader packs or folders are supported: " + name);
            }
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
        RustRenderNeoForgeMod.LOGGER.info("[RustRender Shaders] Imported external shader pack: {}", name);
        return name;
    }

    private static void copyDirectory(Path src, Path dst) throws IOException {
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path p : walk.toList()) {
                Path rel = src.relativize(p);
                Path out = dst.resolve(rel);
                if (Files.isDirectory(p)) {
                    Files.createDirectories(out);
                } else {
                    Files.createDirectories(out.getParent());
                    Files.copy(p, out, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    /**
     * Opens a native OS file picker asynchronously so Minecraft's render thread never stalls.
     */
    public static void pickAndImportShaderPackAsync(Consumer<String> onImported, Consumer<String> onError) {
        Thread picker = new Thread(() -> {
            try {
                Path picked = openNativeFileDialog();
                if (picked == null) return;
                String importedName = importShaderPack(picked);
                Minecraft.getInstance().execute(() -> onImported.accept(importedName));
            } catch (Exception e) {
                RustRenderNeoForgeMod.LOGGER.warn("[RustRender Shaders] Import failed: {}", e.getMessage());
                Minecraft.getInstance().execute(() -> onError.accept(e.getMessage()));
            }
        }, "RustRender-ShaderPack-Import");
        picker.setDaemon(true);
        picker.start();
    }

    private static Path openNativeFileDialog() throws IOException, InterruptedException {
        // 1. Try LWJGL TinyFileDialogs via reflection if available on classpath
        try {
            Class<?> tfd = Class.forName("org.lwjgl.util.tinyfd.TinyFileDialogs");
            Method m = tfd.getMethod("tinyfd_openFileDialog", CharSequence.class, CharSequence.class,
                    org.lwjgl.PointerBuffer.class, CharSequence.class, boolean.class);
            Object res = m.invoke(null, "导入光影包 (.zip)", getShaderPacksDir().toString(), null, "Shader Packs (*.zip)", false);
            if (res instanceof String s && !s.isBlank()) {
                return Path.of(s.trim());
            }
            return null;
        } catch (Throwable ignored) {}

        // 2. Native OS fallback (Windows PowerShell WinForms dialog, macOS osascript, Linux zenity)
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        ProcessBuilder pb;
        if (os.contains("win")) {
            String ps = "Add-Type -AssemblyName System.Windows.Forms; "
                    + "$d = New-Object System.Windows.Forms.OpenFileDialog; "
                    + "$d.Title = '选择光影包 (.zip)'; "
                    + "$d.Filter = 'Shader Packs (*.zip)|*.zip|All Files (*.*)|*.*'; "
                    + "$d.Multiselect = $false; "
                    + "if ($d.ShowDialog() -eq [System.Windows.Forms.DialogResult]::OK) { Write-Output $d.FileName }";
            pb = new ProcessBuilder("powershell.exe", "-NoProfile", "-STA", "-Command", ps);
        } else if (os.contains("mac")) {
            pb = new ProcessBuilder("osascript", "-e",
                    "POSIX path of (choose file of type {\"zip\"} with prompt \"Select Shader Pack (.zip)\")");
        } else {
            pb = new ProcessBuilder("zenity", "--file-selection", "--title=Select Shader Pack (.zip)",
                    "--file-filter=Shader Packs (*.zip) | *.zip");
        }
        Process proc = pb.start();
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.isBlank()) sb.append(line.trim());
            }
        }
        proc.waitFor();
        String chosen = sb.toString().trim();
        return chosen.isEmpty() ? null : Path.of(chosen);
    }

    /**
     * Loads all text files under shaders/ from a .zip archive or folder, plus parses shaders.properties and #define options.
     */
    public static LoadedPack loadPack(String packName) throws IOException {
        if (packName == null || packName.isBlank()) return null;
        Path packPath = getShaderPacksDir().resolve(packName);
        if (!Files.exists(packPath)) {
            throw new IOException("Shader pack not found: " + packPath);
        }
        boolean isZip = Files.isRegularFile(packPath);
        Map<String, String> files = new LinkedHashMap<>();

        if (isZip) {
            try (ZipFile zf = new ZipFile(packPath.toFile(), StandardCharsets.UTF_8)) {
                String rootPrefix = detectShadersRootInZip(zf);
                Enumeration<? extends ZipEntry> entries = zf.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry ze = entries.nextElement();
                    if (ze.isDirectory()) continue;
                    String raw = ze.getName().replace('\\', '/');
                    if (!rootPrefix.isEmpty()) {
                        if (!raw.startsWith(rootPrefix)) continue;
                        raw = raw.substring(rootPrefix.length());
                    }
                    if (!isShaderTextFile(raw)) continue;
                    try (InputStream is = zf.getInputStream(ze)) {
                        files.put(normalizeKey(raw), new String(is.readAllBytes(), StandardCharsets.UTF_8));
                    }
                }
            }
        } else {
            Path root = Files.isDirectory(packPath.resolve("shaders")) ? packPath.resolve("shaders") : packPath;
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path p : walk.toList()) {
                    if (!Files.isRegularFile(p)) continue;
                    String rel = root.relativize(p).toString().replace('\\', '/');
                    if (!isShaderTextFile(rel)) continue;
                    files.put(normalizeKey(rel), Files.readString(p, StandardCharsets.UTF_8));
                }
            }
        }

        Map<String, String> props = new LinkedHashMap<>();
        Map<String, Map<String, String>> profiles = new LinkedHashMap<>();
        String propsText = files.get("shaders.properties");
        if (propsText != null) {
            parseShadersProperties(propsText, props, profiles);
        }

        List<ShaderOption> options = parseConfigurableOptions(files);
        return new LoadedPack(packName, packPath, isZip, files, props, profiles, options);
    }

    private static String detectShadersRootInZip(ZipFile zf) {
        Enumeration<? extends ZipEntry> entries = zf.entries();
        while (entries.hasMoreElements()) {
            String n = entries.nextElement().getName().replace('\\', '/');
            int idx = n.indexOf("shaders/");
            if (idx >= 0) {
                return n.substring(0, idx + "shaders/".length());
            }
        }
        return "";
    }

    private static boolean isShaderTextFile(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".vsh") || lower.endsWith(".fsh") || lower.endsWith(".gsh")
                || lower.endsWith(".csh") || lower.endsWith(".glsl") || lower.endsWith(".inc")
                || lower.endsWith(".properties") || lower.endsWith(".lang");
    }

    private static String normalizeKey(String path) {
        String p = path.replace('\\', '/');
        while (p.startsWith("/")) p = p.substring(1);
        if (p.startsWith("shaders/")) p = p.substring("shaders/".length());
        return p;
    }

    private static void parseShadersProperties(
            String content, Map<String, String> props, Map<String, Map<String, String>> profiles) {
        String[] lines = content.split("\\r?\\n");
        StringBuilder continued = new StringBuilder();
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.endsWith("\\")) {
                continued.append(line, 0, line.length() - 1).append(' ');
                continue;
            }
            if (!continued.isEmpty()) {
                line = continued.append(line).toString();
                continued.setLength(0);
            }
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq).trim();
            String v = line.substring(eq + 1).trim();
            props.put(k, v);
            if (k.startsWith("profile.")) {
                String profName = k.substring("profile.".length()).trim();
                Map<String, String> map = new LinkedHashMap<>();
                for (String tok : v.split("\\s+")) {
                    if (tok.isEmpty() || tok.startsWith("profile.")) continue;
                    if (tok.startsWith("!")) {
                        map.put(tok.substring(1), "false");
                    } else if (tok.contains("=")) {
                        int teq = tok.indexOf('=');
                        map.put(tok.substring(0, teq), tok.substring(teq + 1));
                    } else {
                        map.put(tok, "true");
                    }
                }
                profiles.put(profName, map);
            }
        }
    }

    private static List<ShaderOption> parseConfigurableOptions(Map<String, String> files) {
        Map<String, ShaderOption> found = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : files.entrySet()) {
            String fn = e.getKey().toLowerCase(Locale.ROOT);
            if (!(fn.endsWith(".glsl") || fn.endsWith(".fsh") || fn.endsWith(".vsh"))) continue;
            String[] lines = e.getValue().split("\\r?\\n");
            for (String line : lines) {
                if (!line.contains("#define")) continue;
                Matcher m = DEFINE_OPT_PATTERN.matcher(line);
                if (!m.matches()) continue;
                boolean commentedOut = m.group(1) != null;
                String key = m.group(2);
                String val = m.group(3) != null ? m.group(3).trim() : "";
                String choices = m.group(4);
                if (key.startsWith("MC_") || key.startsWith("GL_") || key.endsWith("_INCLUDED")
                        || key.endsWith("_GLSL") || key.endsWith("_H") || found.containsKey(key)) {
                    continue;
                }
                if (choices != null && !choices.isBlank()) {
                    List<String> list = new ArrayList<>();
                    for (String tok : choices.trim().split("\\s+")) {
                        if (!tok.isBlank()) list.add(tok);
                    }
                    if (!list.isEmpty()) {
                        found.put(key, new ShaderOption(key, false, val.isEmpty() ? list.get(0) : val, list));
                    }
                } else if (val.isEmpty() && (commentedOut || line.contains("//"))) {
                    found.put(key, new ShaderOption(key, true, commentedOut ? "false" : "true",
                            List.of("false", "true")));
                }
                if (found.size() >= 64) break;
            }
            if (found.size() >= 64) break;
        }
        return new ArrayList<>(found.values());
    }

    public static Map<String, String> emptyMap() {
        return Collections.emptyMap();
    }
}
