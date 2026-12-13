package com.rustrender.neoforge.shader;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OptiFine / Iris GLSL preprocessor & Core-Profile compatibility transformer.
 * Resolves #include directives, injects standard MC/Iris macros, applies pack #define
 * overrides, parses DRAWBUFFERS/RENDERTARGETS directives, and upgrades legacy
 * GLSL 120/130/compatibility shaders to valid OpenGL 330 core shaders.
 */
public final class ShaderPackPreprocessor {
    private static final Pattern INCLUDE_PATTERN = Pattern.compile("^\\s*#include\\s+\"([^\"]+)\"\\s*$");
    private static final Pattern VERSION_PATTERN = Pattern.compile("^\\s*#version\\s+(\\d+)(.*)$");
    private static final Pattern DRAWBUFFERS_PATTERN = Pattern.compile("/\\*\\s*DRAWBUFFERS\\s*:\\s*([0-9A-Za-z]+)\\s*\\*/");
    private static final Pattern RENDERTARGETS_PATTERN = Pattern.compile("/\\*\\s*RENDERTARGETS\\s*:\\s*([0-9,\\s]+)\\s*\\*/");
    private static final Pattern DEFINE_KEY_PATTERN = Pattern.compile("^(\\s*)(//)?\\s*#define\\s+([A-Z][A-Z0-9_]+)(\\s+.*)?$");
    private static final Pattern SHADOW_RES_PATTERN = Pattern.compile("const\\s+int\\s+shadowMapResolution\\s*=\\s*(\\d+)\\s*;");

    public record ProcessedShader(
            String source,
            int[] drawBuffers,
            int declaredShadowRes) {}

    private ShaderPackPreprocessor() {}

    public static ProcessedShader preprocess(
            ShaderPackManager.LoadedPack pack,
            String entryPath,
            boolean isFragment,
            Map<String, String> optionOverrides,
            int maxShadowDistChunks,
            int configuredShadowRes) {
        String raw = pack.files().get(entryPath);
        if (raw == null) return null;

        // 1. Recursively expand #include directives
        String expanded = expandIncludes(pack.files(), entryPath, raw, 0);

        // 2. Apply user #define overrides from Shader Pack Options / Profiles
        if (optionOverrides != null && !optionOverrides.isEmpty()) {
            expanded = applyOptionOverrides(expanded, optionOverrides);
        }

        // 3. Extract OptiFine/Iris metadata comments (DRAWBUFFERS / RENDERTARGETS / shadowMapResolution)
        int[] drawBuffers = parseDrawBuffers(expanded);
        int declaredShadowRes = configuredShadowRes;
        Matcher sm = SHADOW_RES_PATTERN.matcher(expanded);
        if (sm.find()) {
            try {
                int parsed = Integer.parseInt(sm.group(1));
                if (parsed >= 256 && parsed <= 8192) declaredShadowRes = parsed;
            } catch (NumberFormatException ignored) {}
        }

        // 4. Transform to valid OpenGL Core Profile GLSL while keeping full OptiFine/Iris compatibility
        String coreGlsl = transformToCoreProfile(expanded, isFragment, maxShadowDistChunks, declaredShadowRes);
        return new ProcessedShader(coreGlsl, drawBuffers, declaredShadowRes);
    }

    private static String expandIncludes(Map<String, String> files, String currentPath, String src, int depth) {
        if (depth > 24) return src;
        String baseDir = "";
        int slash = currentPath.lastIndexOf('/');
        if (slash >= 0) baseDir = currentPath.substring(0, slash + 1);

        StringBuilder out = new StringBuilder(src.length() + 512);
        String[] lines = src.split("\\r?\\n");
        for (String line : lines) {
            Matcher m = INCLUDE_PATTERN.matcher(line);
            if (m.matches()) {
                String inc = m.group(1).replace('\\', '/').trim();
                String resolved = resolveIncludePath(baseDir, inc);
                String incSrc = files.get(resolved);
                if (incSrc == null && inc.startsWith("/")) {
                    incSrc = files.get(inc.substring(1));
                }
                if (incSrc != null) {
                    out.append("// --- begin include ").append(resolved).append(" ---\n");
                    out.append(expandIncludes(files, resolved, incSrc, depth + 1)).append('\n');
                    out.append("// --- end include ").append(resolved).append(" ---\n");
                } else {
                    out.append("// [RustRender] Unresolved include: ").append(inc).append('\n');
                }
            } else {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }

    private static String resolveIncludePath(String baseDir, String inc) {
        String raw;
        if (inc.startsWith("/")) {
            raw = inc.substring(1);
            if (raw.startsWith("shaders/")) raw = raw.substring("shaders/".length());
        } else {
            raw = baseDir + inc;
        }
        String[] parts = raw.split("/");
        List<String> stack = new ArrayList<>();
        for (String p : parts) {
            if (p.isEmpty() || p.equals(".")) continue;
            if (p.equals("..")) {
                if (!stack.isEmpty()) stack.remove(stack.size() - 1);
            } else {
                stack.add(p);
            }
        }
        return String.join("/", stack);
    }

    private static String applyOptionOverrides(String src, Map<String, String> overrides) {
        StringBuilder out = new StringBuilder(src.length());
        for (String line : src.split("\\r?\\n")) {
            if (line.contains("#define")) {
                Matcher m = DEFINE_KEY_PATTERN.matcher(line);
                if (m.matches()) {
                    String indent = m.group(1);
                    String key = m.group(3);
                    if (overrides.containsKey(key)) {
                        String val = overrides.get(key);
                        if ("false".equalsIgnoreCase(val)) {
                            out.append(indent).append("//#define ").append(key).append('\n');
                        } else if ("true".equalsIgnoreCase(val)) {
                            out.append(indent).append("#define ").append(key).append('\n');
                        } else {
                            out.append(indent).append("#define ").append(key).append(' ').append(val).append('\n');
                        }
                        continue;
                    }
                }
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    private static int[] parseDrawBuffers(String src) {
        Matcher rt = RENDERTARGETS_PATTERN.matcher(src);
        if (rt.find()) {
            String[] toks = rt.group(1).split(",");
            List<Integer> list = new ArrayList<>();
            for (String t : toks) {
                try {
                    int idx = Integer.parseInt(t.trim());
                    if (idx >= 0 && idx < 8) list.add(idx);
                } catch (NumberFormatException ignored) {}
            }
            if (!list.isEmpty()) return list.stream().mapToInt(Integer::intValue).toArray();
        }
        Matcher db = DRAWBUFFERS_PATTERN.matcher(src);
        if (db.find()) {
            String digits = db.group(1);
            List<Integer> list = new ArrayList<>();
            for (int i = 0; i < digits.length(); i++) {
                char ch = digits.charAt(i);
                if (ch >= '0' && ch <= '7') list.add(ch - '0');
            }
            if (!list.isEmpty()) return list.stream().mapToInt(Integer::intValue).toArray();
        }
        return new int[]{0};
    }

    private static String transformToCoreProfile(
            String src, boolean isFragment, int maxShadowDistChunks, int shadowRes) {
        int glslVersion = 330;
        boolean needsLegacyShim = false;

        StringBuilder body = new StringBuilder(src.length() + 1024);
        boolean foundVersion = false;
        for (String line : src.split("\\r?\\n")) {
            Matcher vm = VERSION_PATTERN.matcher(line);
            if (!foundVersion && vm.matches()) {
                foundVersion = true;
                int v = Integer.parseInt(vm.group(1));
                String rest = vm.group(2) != null ? vm.group(2).toLowerCase(Locale.ROOT) : "";
                if (v < 330 || rest.contains("compatibility")) {
                    glslVersion = Math.max(330, v);
                    needsLegacyShim = true;
                } else {
                    glslVersion = v;
                }
                continue;
            }
            body.append(line).append('\n');
        }
        if (!foundVersion) needsLegacyShim = true;

        String code = body.toString();
        if (code.contains("gl_FragColor") || code.contains("gl_FragData")
                || code.contains("gl_Vertex") || code.contains("gl_MultiTexCoord0")
                || code.contains("gl_TexCoord") || code.contains("gl_ModelViewProjectionMatrix")
                || code.contains("varying ") || code.contains("attribute ")
                || code.contains("texture2D(") || code.contains("shadow2D(")) {
            needsLegacyShim = true;
        }

        if (needsLegacyShim) {
            code = rewriteLegacySyntax(code, isFragment);
        }

        StringBuilder preamble = new StringBuilder(1536);
        preamble.append("#version ").append(glslVersion).append(" core\n");
        preamble.append("#define MC_VERSION 12101\n");
        preamble.append("#define MC_GL_VERSION 460\n");
        preamble.append("#define MC_GLSL_VERSION ").append(glslVersion).append('\n');
        preamble.append("#define MC_RENDER_QUALITY 1.0\n");
        preamble.append("#define MC_SHADOW_QUALITY 1.0\n");
        preamble.append("#define MC_HAND_DEPTH 0.125\n");
        preamble.append("#define IRIS_TAG_SUPPORT 2\n");
        preamble.append("#define RUSTRENDER_EXTERNAL_SHADER 1\n");
        preamble.append("#define RR_MAX_SHADOW_DISTANCE ").append(maxShadowDistChunks * 16.0f).append('\n');
        preamble.append("#define RR_SHADOW_RESOLUTION ").append(shadowRes).append('\n');

        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) preamble.append("#define MC_OS_WINDOWS\n");
        else if (os.contains("mac")) preamble.append("#define MC_OS_MAC\n");
        else preamble.append("#define MC_OS_LINUX\n");

        if (needsLegacyShim) {
            if (!isFragment) {
                preamble.append("layout(location = 0) in vec4 rr_Vertex;\n");
                preamble.append("layout(location = 1) in vec4 rr_MultiTexCoord0;\n");
                preamble.append("layout(location = 2) in vec4 rr_MultiTexCoord1;\n");
                preamble.append("layout(location = 3) in vec4 rr_Color;\n");
                preamble.append("layout(location = 4) in vec3 rr_Normal;\n");
                preamble.append("uniform mat4 rr_ModelViewMatrix;\n");
                preamble.append("uniform mat4 rr_ProjectionMatrix;\n");
                preamble.append("uniform mat4 rr_ModelViewProjectionMatrix;\n");
                preamble.append("uniform mat4 rr_TextureMatrix[4];\n");
                preamble.append("out vec4 rr_TexCoord[8];\n");
                preamble.append("out vec4 rr_FrontColor;\n");
                preamble.append("out float rr_FogFragCoord;\n");
                preamble.append("#define gl_Vertex rr_Vertex\n");
                preamble.append("#define gl_MultiTexCoord0 rr_MultiTexCoord0\n");
                preamble.append("#define gl_MultiTexCoord1 rr_MultiTexCoord1\n");
                preamble.append("#define gl_Color rr_Color\n");
                preamble.append("#define gl_Normal rr_Normal\n");
                preamble.append("#define gl_ModelViewMatrix rr_ModelViewMatrix\n");
                preamble.append("#define gl_ProjectionMatrix rr_ProjectionMatrix\n");
                preamble.append("#define gl_ModelViewProjectionMatrix rr_ModelViewProjectionMatrix\n");
                preamble.append("#define gl_TextureMatrix rr_TextureMatrix\n");
                preamble.append("#define gl_TexCoord rr_TexCoord\n");
                preamble.append("#define gl_FrontColor rr_FrontColor\n");
                preamble.append("#define gl_FogFragCoord rr_FogFragCoord\n");
                preamble.append("vec4 ftransform() { return rr_ModelViewProjectionMatrix * rr_Vertex; }\n");
            } else {
                preamble.append("in vec4 rr_TexCoord[8];\n");
                preamble.append("in vec4 rr_FrontColor;\n");
                preamble.append("in float rr_FogFragCoord;\n");
                preamble.append("layout(location = 0) out vec4 rr_FragData0;\n");
                preamble.append("layout(location = 1) out vec4 rr_FragData1;\n");
                preamble.append("layout(location = 2) out vec4 rr_FragData2;\n");
                preamble.append("layout(location = 3) out vec4 rr_FragData3;\n");
                preamble.append("layout(location = 4) out vec4 rr_FragData4;\n");
                preamble.append("layout(location = 5) out vec4 rr_FragData5;\n");
                preamble.append("layout(location = 6) out vec4 rr_FragData6;\n");
                preamble.append("layout(location = 7) out vec4 rr_FragData7;\n");
                preamble.append("#define gl_TexCoord rr_TexCoord\n");
                preamble.append("#define gl_Color rr_FrontColor\n");
                preamble.append("#define gl_FogFragCoord rr_FogFragCoord\n");
                preamble.append("#define gl_FragColor rr_FragData0\n");
            }
            preamble.append("struct rr_FogParameters { vec4 color; float density; float start; float end; float scale; };\n");
            preamble.append("uniform rr_FogParameters rr_Fog;\n");
            preamble.append("#define gl_Fog rr_Fog\n");
            preamble.append("vec4 rr_shadow2D(sampler2DShadow s, vec3 p) { return vec4(texture(s, p)); }\n");
            preamble.append("vec4 rr_shadow2D(sampler2D s, vec3 p) { float d = texture(s, p.xy).r; return vec4(p.z <= d ? 1.0 : 0.0); }\n");
        }

        preamble.append(code);
        return preamble.toString();
    }

    private static String rewriteLegacySyntax(String code, boolean isFragment) {
        String s = code;
        // Replace attribute / varying qualifiers cleanly
        if (!isFragment) {
            s = s.replaceAll("(?m)^(\\s*)attribute\\s+", "$1in ");
            s = s.replaceAll("(?m)^(\\s*)varying\\s+", "$1out ");
            s = s.replaceAll("(?m)^(\\s*)(flat|smooth|noperspective)\\s+varying\\s+", "$1$2 out ");
        } else {
            s = s.replaceAll("(?m)^(\\s*)varying\\s+", "$1in ");
            s = s.replaceAll("(?m)^(\\s*)(flat|smooth|noperspective)\\s+varying\\s+", "$1$2 in ");
            // Replace gl_FragData[0..7] -> rr_FragData0..7 so explicit layout locations bind seamlessly
            for (int i = 0; i < 8; i++) {
                s = s.replace("gl_FragData[" + i + "]", "rr_FragData" + i);
            }
        }
        // Replace legacy texture lookup functions with GLSL 330 core equivalents
        s = s.replaceAll("\\btexture2D\\s*\\(", "texture(");
        s = s.replaceAll("\\btexture3D\\s*\\(", "texture(");
        s = s.replaceAll("\\btextureCube\\s*\\(", "texture(");
        s = s.replaceAll("\\btexture2DLod\\s*\\(", "textureLod(");
        s = s.replaceAll("\\btexture2DGradARB\\s*\\(", "textureGrad(");
        s = s.replaceAll("\\btexture2DProj\\s*\\(", "textureProj(");
        s = s.replaceAll("\\bshadow2D\\s*\\(", "rr_shadow2D(");
        // Strip legacy #extension GL_ARB_shader_texture_lod lines that can fail on strict core drivers
        s = s.replaceAll("(?m)^\\s*#extension\\s+GL_ARB_shader_texture_lod\\s*:.*$", "// stripped GL_ARB_shader_texture_lod");
        return s;
    }
}
