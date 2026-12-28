package com.skinmenu.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.skinmenu.SkinMenuClient;
import com.skinmenu.api.ProfileData.ApiException;
import com.skinmenu.api.ProfileData.CapeInfo;
import com.skinmenu.api.ProfileData.SkinInfo;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MinecraftServicesClient {
    private static final String BASE_URL = "https://api.minecraftservices.com";
    private static final String PROFILE_URL = BASE_URL + "/minecraft/profile";
    private static final String SKINS_URL = BASE_URL + "/minecraft/profile/skins";
    private static final String ACTIVE_SKIN_URL = BASE_URL + "/minecraft/profile/skins/active";
    private static final String ACTIVE_CAPE_URL = BASE_URL + "/minecraft/profile/capes/active";
    private static final String ALLOWED_TEXTURE_HOST = "textures.minecraft.net";
    private static final int MAX_TEXTURE_BYTES = 2 * 1024 * 1024;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);

    private final ExecutorService executor;
    private final HttpClient httpClient;

    public MinecraftServicesClient() {
        this.executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "skinmenu-io");
            thread.setDaemon(true);
            return thread;
        });
        // Keep HttpClient on its own internal executor so response tasks never starve behind caller tasks.
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public boolean hasValidToken() {
        String token = currentToken();
        return token != null && !token.isBlank() && !"0".equals(token);
    }

    public String currentUsername() {
        User user = Minecraft.getInstance().getUser();
        return user != null ? user.getName() : "";
    }

    private String currentToken() {
        User user = Minecraft.getInstance().getUser();
        return user != null ? user.getAccessToken() : null;
    }

    private String requireToken() {
        String token = currentToken();
        if (token == null || token.isBlank() || "0".equals(token)) {
            throw new ApiException("Offline session: sign in via launcher to sync with your account.", 401, true);
        }
        return token;
    }

    public CompletableFuture<ProfileData> fetchProfile() {
        String token;
        try {
            token = requireToken();
        } catch (ApiException e) {
            return CompletableFuture.failedFuture(e);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(PROFILE_URL))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .GET()
                .build();
        return sendStringAsync(request).thenApply(response -> {
            ensureSuccess(response.statusCode(), response.body());
            return parseProfile(response.body());
        });
    }

    public CompletableFuture<Void> uploadSkin(byte[] pngBytes, String variant) {
        String token;
        try {
            token = requireToken();
        } catch (ApiException e) {
            return CompletableFuture.failedFuture(e);
        }
        String normalizedVariant = "slim".equalsIgnoreCase(variant) ? "slim" : "classic";
        return CompletableFuture.supplyAsync(() -> {
            String boundary = "----SkinMenu" + UUID.randomUUID().toString().replace("-", "");
            byte[] body = buildMultipartBody(boundary, normalizedVariant, pngBytes);
            return HttpRequest.newBuilder(URI.create(SKINS_URL))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
        }, this.executor).thenCompose(this::sendStringAsync).thenAccept(response -> {
            ensureSuccess(response.statusCode(), response.body());
        });
    }

    public CompletableFuture<Void> resetSkin() {
        String token;
        try {
            token = requireToken();
        } catch (ApiException e) {
            return CompletableFuture.failedFuture(e);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(ACTIVE_SKIN_URL))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + token)
                .DELETE()
                .build();
        return sendStringAsync(request).thenAccept(response -> {
            ensureSuccess(response.statusCode(), response.body());
        });
    }

    public CompletableFuture<Void> equipCape(String capeId) {
        String token;
        try {
            token = requireToken();
        } catch (ApiException e) {
            return CompletableFuture.failedFuture(e);
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("capeId", capeId);
        HttpRequest request = HttpRequest.newBuilder(URI.create(ACTIVE_CAPE_URL))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                .build();
        return sendStringAsync(request).thenAccept(response -> {
            ensureSuccess(response.statusCode(), response.body());
        });
    }

    public CompletableFuture<Void> hideCape() {
        String token;
        try {
            token = requireToken();
        } catch (ApiException e) {
            return CompletableFuture.failedFuture(e);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(ACTIVE_CAPE_URL))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + token)
                .DELETE()
                .build();
        return sendStringAsync(request).thenAccept(response -> {
            ensureSuccess(response.statusCode(), response.body());
        });
    }

    public CompletableFuture<byte[]> downloadTexture(String rawUrl) {
        URI safeUri;
        try {
            safeUri = normalizeTextureUri(rawUrl);
        } catch (ApiException e) {
            return CompletableFuture.failedFuture(e);
        }
        HttpRequest request = HttpRequest.newBuilder(safeUri)
                .timeout(REQUEST_TIMEOUT)
                .GET()
                .build();
        return this.httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                .handle((response, error) -> {
                    if (error != null) {
                        Throwable cause = unwrapCause(error);
                        SkinMenuClient.LOGGER.warn("Texture download failed for {}: {}", safeUri, cause.getMessage());
                        throw new ApiException("Network error while loading texture.", cause);
                    }
                    return response;
                })
                .thenApplyAsync(response -> {
                    try (InputStream in = response.body()) {
                        if (response.statusCode() < 200 || response.statusCode() >= 300) {
                            SkinMenuClient.LOGGER.warn("Texture download returned HTTP {} for {}", response.statusCode(), safeUri);
                            throw new ApiException("Failed to download texture (HTTP " + response.statusCode() + ").",
                                    response.statusCode(), false);
                        }
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        byte[] buffer = new byte[8192];
                        int total = 0;
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            total += read;
                            if (total > MAX_TEXTURE_BYTES) {
                                throw new ApiException("Texture response exceeded size limit.", -1, false);
                            }
                            out.write(buffer, 0, read);
                        }
                        return out.toByteArray();
                    } catch (ApiException e) {
                        throw e;
                    } catch (IOException e) {
                        SkinMenuClient.LOGGER.warn("Failed reading texture stream for {}: {}", safeUri, e.getMessage());
                        throw new ApiException("Network error while loading texture.", e);
                    }
                }, this.executor);
    }

    private URI normalizeTextureUri(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new ApiException("Missing texture URL.", -1, false);
        }
        URI parsed;
        try {
            parsed = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new ApiException("Invalid texture URL.", e);
        }
        String host = parsed.getHost();
        if (host == null || !ALLOWED_TEXTURE_HOST.equalsIgnoreCase(host)) {
            throw new ApiException("Blocked unexpected texture host.", -1, false);
        }
        String scheme = parsed.getScheme();
        if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
            throw new ApiException("Blocked unsupported texture scheme.", -1, false);
        }
        try {
            return new URI("https", parsed.getUserInfo(), host, -1, parsed.getPath(), parsed.getQuery(), null);
        } catch (Exception e) {
            throw new ApiException("Invalid texture URI.", e);
        }
    }

    private CompletableFuture<HttpResponse<String>> sendStringAsync(HttpRequest request) {
        return this.httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .handle((response, error) -> {
                    if (error != null) {
                        Throwable cause = unwrapCause(error);
                        if (cause instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                            throw new ApiException("Request interrupted.", cause);
                        }
                        throw new ApiException("Could not reach Minecraft services. Check your connection.", cause);
                    }
                    return response;
                });
    }

    private static Throwable unwrapCause(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getClass().getName().endsWith("CompletionException")) {
            current = current.getCause();
        }
        return current;
    }

    private static void ensureSuccess(int status, String body) {
        if (status >= 200 && status < 300) {
            return;
        }
        if (status == 401) {
            throw new ApiException("Session expired or unauthorized. Restart the launcher and sign in.", 401, true);
        }
        if (status == 403) {
            String detail = extractErrorMessage(body);
            throw new ApiException(detail != null ? detail : "Account is not authorized for this action.", 403, false);
        }
        if (status == 429) {
            throw new ApiException("Rate limited by Minecraft services. Wait a moment and try again.", 429, false);
        }
        String detail = extractErrorMessage(body);
        if (detail != null && !detail.isBlank()) {
            throw new ApiException(detail, status, false);
        }
        throw new ApiException("Minecraft services returned HTTP " + status + ".", status, false);
    }

    private static String extractErrorMessage(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(body);
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonObject obj = parsed.getAsJsonObject();
            if (obj.has("errorMessage") && obj.get("errorMessage").isJsonPrimitive()) {
                return obj.get("errorMessage").getAsString();
            }
            if (obj.has("error") && obj.get("error").isJsonPrimitive()) {
                return obj.get("error").getAsString();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static ProfileData parseProfile(String json) {
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            String id = getString(root, "id", "");
            String name = getString(root, "name", "");

            SkinInfo activeSkin = null;
            if (root.has("skins") && root.get("skins").isJsonArray()) {
                JsonArray skins = root.getAsJsonArray("skins");
                for (JsonElement element : skins) {
                    if (!element.isJsonObject()) {
                        continue;
                    }
                    JsonObject skin = element.getAsJsonObject();
                    String state = getString(skin, "state", "");
                    boolean isActive = "ACTIVE".equalsIgnoreCase(state);
                    SkinInfo info = new SkinInfo(
                            getString(skin, "id", ""),
                            getString(skin, "url", ""),
                            getString(skin, "variant", "CLASSIC").toLowerCase(Locale.ROOT),
                            isActive
                    );
                    if (isActive || activeSkin == null) {
                        activeSkin = info;
                    }
                }
            }

            List<CapeInfo> capes = new ArrayList<>();
            if (root.has("capes") && root.get("capes").isJsonArray()) {
                JsonArray capeArray = root.getAsJsonArray("capes");
                for (JsonElement element : capeArray) {
                    if (!element.isJsonObject()) {
                        continue;
                    }
                    JsonObject cape = element.getAsJsonObject();
                    String capeId = getString(cape, "id", "");
                    String url = getString(cape, "url", "");
                    if (capeId.isBlank() || url.isBlank()) {
                        continue;
                    }
                    String alias = getString(cape, "alias", "Cape");
                    boolean isActive = "ACTIVE".equalsIgnoreCase(getString(cape, "state", ""));
                    capes.add(new CapeInfo(capeId, alias, url, isActive));
                }
            }

            return new ProfileData(id, name, activeSkin, List.copyOf(capes));
        } catch (Exception e) {
            throw new ApiException("Unexpected response from Minecraft services.", e);
        }
    }

    private static String getString(JsonObject obj, String key, String fallback) {
        if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
            return obj.get(key).getAsString();
        }
        return fallback;
    }

    private static byte[] buildMultipartBody(String boundary, String variant, byte[] pngBytes) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(pngBytes.length + 512);
            String crlf = "\r\n";

            String variantPart = "--" + boundary + crlf
                    + "Content-Disposition: form-data; name=\"variant\"" + crlf
                    + crlf
                    + variant + crlf;
            out.write(variantPart.getBytes(StandardCharsets.UTF_8));

            String fileHeader = "--" + boundary + crlf
                    + "Content-Disposition: form-data; name=\"file\"; filename=\"skin.png\"" + crlf
                    + "Content-Type: image/png" + crlf
                    + crlf;
            out.write(fileHeader.getBytes(StandardCharsets.UTF_8));
            out.write(pngBytes);
            out.write(crlf.getBytes(StandardCharsets.UTF_8));

            String closing = "--" + boundary + "--" + crlf;
            out.write(closing.getBytes(StandardCharsets.UTF_8));
            return out.toByteArray();
        } catch (IOException e) {
            throw new ApiException("Failed to build skin upload request.", e);
        }
    }
}
