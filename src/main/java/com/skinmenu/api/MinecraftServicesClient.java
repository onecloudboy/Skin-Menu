package com.skinmenu.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.skinmenu.SkinMenuClient;
import com.skinmenu.api.ProfileData.ApiException;
import com.skinmenu.api.ProfileData.CapeInfo;
import com.skinmenu.api.ProfileData.SkinInfo;
import com.skinmenu.storage.SkinCache;
import com.skinmenu.texture.SkinImageUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

public final class MinecraftServicesClient {
    public record ResolvedSkin(String name, String variant, String sourceUrl, byte[] pngBytes) {
    }

    private static final String BASE_URL = "https://api.minecraftservices.com";
    private static final String PROFILE_URL = BASE_URL + "/minecraft/profile";
    private static final String SKINS_URL = BASE_URL + "/minecraft/profile/skins";
    private static final String ACTIVE_CAPE_URL = BASE_URL + "/minecraft/profile/capes/active";
    private static final String MOJANG_PROFILE_BY_NAME_URL = "https://api.mojang.com/users/profiles/minecraft/";
    private static final String SESSION_PROFILE_URL = "https://sessionserver.mojang.com/session/minecraft/profile/";
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{1,16}$");
    private static final Pattern UUID_HEX_PATTERN = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern SCHEME_PREFIX_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*://.*");
    private static final Pattern UNSUPPORTED_COLON_SCHEME_PATTERN =
            Pattern.compile("^(?i)(file|ftp|ftps|javascript|data|mailto|about|blob|view-source|ws|wss):.*");
    private static final int MAX_TEXTURE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_IMPORT_SKIN_BYTES = 1024 * 1024;
    private static final int MAX_API_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_REDIRECTS = 3;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final long IDLE_THREAD_TIMEOUT_SECONDS = 30L;

    private volatile ExecutorService executor;
    private volatile ExecutorService dnsExecutor;
    private volatile HttpClient httpClient;

    public MinecraftServicesClient() {
    }

    private ExecutorService ioExecutor() {
        ExecutorService current = this.executor;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (this.executor == null) {
                this.executor = createTimedPool(2, "skinmenu-io");
            }
            return this.executor;
        }
    }

    private ExecutorService dnsExecutor() {
        ExecutorService current = this.dnsExecutor;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (this.dnsExecutor == null) {
                this.dnsExecutor = createTimedPool(2, "skinmenu-dns");
            }
            return this.dnsExecutor;
        }
    }

    private HttpClient httpClient() {
        HttpClient current = this.httpClient;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (this.httpClient == null) {
                // Keep HttpClient on its own internal executor and disable redirects so requests stay on pinned hosts.
                this.httpClient = HttpClient.newBuilder()
                        .connectTimeout(CONNECT_TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
            }
            return this.httpClient;
        }
    }

    private static ExecutorService createTimedPool(int maxThreads, String threadName) {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                maxThreads,
                maxThreads,
                IDLE_THREAD_TIMEOUT_SECONDS,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                runnable -> {
                    Thread thread = new Thread(runnable, threadName);
                    thread.setDaemon(true);
                    return thread;
                }
        );
        pool.allowCoreThreadTimeOut(true);
        return pool;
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

    private <T> CompletableFuture<T> withAuthToken(Function<String, CompletableFuture<T>> action) {
        String token;
        try {
            token = requireToken();
        } catch (ApiException e) {
            return CompletableFuture.failedFuture(e);
        }
        return action.apply(token);
    }

    public CompletableFuture<ProfileData> fetchProfile() {
        return withAuthToken(token -> {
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
        });
    }

    public CompletableFuture<Void> uploadSkin(byte[] pngBytes, String variant) {
        String normalizedVariant = "slim".equalsIgnoreCase(variant) ? "slim" : "classic";
        return withAuthToken(token -> CompletableFuture.supplyAsync(() -> {
            String boundary = "----SkinMenu" + UUID.randomUUID().toString().replace("-", "");
            byte[] body = buildMultipartBody(boundary, normalizedVariant, pngBytes);
            return HttpRequest.newBuilder(URI.create(SKINS_URL))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
        }, ioExecutor()).thenCompose(this::sendStringAsync).thenAccept(response -> {
            ensureSuccess(response.statusCode(), response.body());
        }));
    }

    public CompletableFuture<Void> equipCape(String capeId) {
        return withAuthToken(token -> {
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
        });
    }

    public CompletableFuture<Void> hideCape() {
        return withAuthToken(token -> {
            HttpRequest request = HttpRequest.newBuilder(URI.create(ACTIVE_CAPE_URL))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Authorization", "Bearer " + token)
                    .DELETE()
                    .build();
            return sendStringAsync(request).thenAccept(response -> {
                ensureSuccess(response.statusCode(), response.body());
            });
        });
    }

    public CompletableFuture<byte[]> downloadTexture(String rawUrl) {
        URI safeUri;
        try {
            safeUri = normalizeTextureUri(rawUrl);
        } catch (ApiException e) {
            return CompletableFuture.failedFuture(e);
        }
        return downloadBytesAsync(safeUri, MAX_TEXTURE_BYTES);
    }

    public CompletableFuture<ResolvedSkin> fetchSkinByUsername(String rawUsername) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            return CompletableFuture.failedFuture(
                    new ApiException("Enter a valid Minecraft username (1-16 letters, numbers, or _).", -1, false)
            );
        }

        HttpRequest lookupRequest = HttpRequest.newBuilder(URI.create(MOJANG_PROFILE_BY_NAME_URL + username))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .GET()
                .build();

        return sendStringAsync(lookupRequest).thenCompose(response -> {
            if (response.statusCode() == 204 || response.statusCode() == 404) {
                return CompletableFuture.failedFuture(
                        new ApiException("Player \"" + username + "\" was not found.", 404, false)
                );
            }
            try {
                ensureSuccess(response.statusCode(), response.body());
                JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
                String uuid = getString(root, "id", "").trim();
                String canonicalName = getString(root, "name", username).trim();
                if (!UUID_HEX_PATTERN.matcher(uuid).matches()) {
                    throw new ApiException("Unexpected profile response from Mojang.", -1, false);
                }
                HttpRequest sessionRequest = HttpRequest.newBuilder(URI.create(SESSION_PROFILE_URL + uuid))
                        .timeout(REQUEST_TIMEOUT)
                        .header("Accept", "application/json")
                        .GET()
                        .build();
                return sendStringAsync(sessionRequest).thenCompose(sessionResponse -> {
                    try {
                        ensureSuccess(sessionResponse.statusCode(), sessionResponse.body());
                        SkinInfo resolved = parseSessionSkin(sessionResponse.body(), canonicalName);
                        String normalizedUrl = SkinCache.normalizeTextureUrl(resolved.url());
                        if (normalizedUrl == null) {
                            throw new ApiException("Blocked invalid or unexpected skin texture URL.", -1, false);
                        }
                        return downloadTexture(normalizedUrl)
                                .thenApply(bytes -> new ResolvedSkin(canonicalName, resolved.variant(), normalizedUrl, bytes));
                    } catch (ApiException e) {
                        return CompletableFuture.failedFuture(e);
                    }
                });
            } catch (ApiException e) {
                return CompletableFuture.failedFuture(e);
            } catch (Exception e) {
                return CompletableFuture.failedFuture(new ApiException("Unexpected response from Mojang.", e));
            }
        });
    }

    public CompletableFuture<ResolvedSkin> downloadSkinFromUrl(String rawUrl) {
        return CompletableFuture.supplyAsync(() -> {
            String trimmed = rawUrl == null ? "" : rawUrl.trim();
            boolean upgradedFromHttp = trimmed.regionMatches(true, 0, "http://", 0, 7);
            ValidatedTarget target = normalizeAndValidateImportTarget(trimmed);
            return new ImportTarget(target, upgradedFromHttp);
        }, dnsExecutor()).thenCompose(target -> downloadWithValidatedRedirects(
                target.target(), MAX_IMPORT_SKIN_BYTES, target.upgradedFromHttp(), MAX_REDIRECTS
        ).thenApply(result -> {
            String normalizedMojangUrl = SkinCache.normalizeTextureUrl(result.finalUri().toString());
            String name = deriveSkinNameFromUrl(result.finalUri());
            return new ResolvedSkin(name, null, normalizedMojangUrl, result.bytes());
        }));
    }

    private record ValidatedTarget(URI uri, InetAddress pinnedAddress) {
    }

    private record ImportTarget(ValidatedTarget target, boolean upgradedFromHttp) {
    }

    private record DownloadedBytes(URI finalUri, byte[] bytes) {
    }

    private record TextResponse(int statusCode, String body) {
    }

    private CompletableFuture<DownloadedBytes> downloadWithValidatedRedirects(
            ValidatedTarget target,
            int maxBytes,
            boolean upgradedFromHttp,
            int redirectsLeft
    ) {
        return CompletableFuture.supplyAsync(() -> executePinnedGet(target, maxBytes, upgradedFromHttp), ioExecutor())
                .thenCompose(outcome -> {
                    if (outcome.redirectLocation() == null) {
                        return CompletableFuture.completedFuture(outcome.downloaded());
                    }
                    if (redirectsLeft <= 0) {
                        return CompletableFuture.failedFuture(
                                new ApiException("Too many redirects while loading skin.", outcome.statusCode(), false)
                        );
                    }
                    String location = outcome.redirectLocation().trim();
                    if (location.isEmpty()) {
                        return CompletableFuture.failedFuture(
                                new ApiException("Invalid redirect response while loading skin.", outcome.statusCode(), false)
                        );
                    }
                    URI nextUri;
                    try {
                        nextUri = target.uri().resolve(location);
                    } catch (IllegalArgumentException e) {
                        return CompletableFuture.failedFuture(
                                new ApiException("Invalid redirect target while loading skin.", e)
                        );
                    }
                    return CompletableFuture.supplyAsync(() -> validatePublicHttpsTarget(nextUri.toString()), dnsExecutor())
                            .thenCompose(validated -> downloadWithValidatedRedirects(validated, maxBytes, false, redirectsLeft - 1));
                });
    }

    private record PinnedGetOutcome(int statusCode, String redirectLocation, DownloadedBytes downloaded) {
    }

    private static PinnedGetOutcome executePinnedGet(ValidatedTarget target, int maxBytes, boolean upgradedFromHttp) {
        URI safeUri = target.uri();
        String host = stripIpv6Brackets(safeUri.getHost());
        int port = safeUri.getPort() == -1 ? 443 : safeUri.getPort();
        int connectMs = (int) CONNECT_TIMEOUT.toMillis();
        int readMs = (int) REQUEST_TIMEOUT.toMillis();
        HttpsURLConnection connection = null;
        try {
            URL url = safeUri.toURL();
            connection = (HttpsURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(connectMs);
            connection.setReadTimeout(readMs);
            connection.setRequestMethod("GET");
            connection.setSSLSocketFactory(new PinnedSSLSocketFactory(target.pinnedAddress(), host, port, connectMs, readMs));
            connection.connect();

            int status = connection.getResponseCode();
            if (isRedirectStatus(status)) {
                String location = connection.getHeaderField("Location");
                return new PinnedGetOutcome(status, location == null ? "" : location, null);
            }
            InputStream stream = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            byte[] bytes = readStreamBytes(stream, status, safeUri, maxBytes, true);
            return new PinnedGetOutcome(status, null, new DownloadedBytes(safeUri, bytes));
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Skin import download failed for {}: {}", redactUrl(safeUri), e.getMessage());
            if (e instanceof SSLException || (upgradedFromHttp && e instanceof ConnectException)) {
                throw new ApiException("Could not load that link securely over HTTPS. Check that the site supports HTTPS.", e);
            }
            if (upgradedFromHttp) {
                throw new ApiException("Could not load that link over HTTPS. Check the link and try again.", e);
            }
            throw new ApiException("Network error while loading skin.", e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static final class PinnedSSLSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate = (SSLSocketFactory) SSLSocketFactory.getDefault();
        private final InetAddress pinnedAddress;
        private final String expectedHost;
        private final int expectedPort;
        private final int connectTimeoutMs;
        private final int readTimeoutMs;

        private PinnedSSLSocketFactory(
                InetAddress pinnedAddress,
                String expectedHost,
                int expectedPort,
                int connectTimeoutMs,
                int readTimeoutMs
        ) {
            this.pinnedAddress = pinnedAddress;
            this.expectedHost = expectedHost;
            this.expectedPort = expectedPort;
            this.connectTimeoutMs = connectTimeoutMs;
            this.readTimeoutMs = readTimeoutMs;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return this.delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return this.delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket() throws IOException {
            return createPinnedSocket();
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            if (s != null && s.isConnected()) {
                return configureTlsSocket((SSLSocket) this.delegate.createSocket(s, this.expectedHost, port, autoClose));
            }
            return createPinnedSocket();
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return createPinnedSocket();
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return createPinnedSocket();
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return createPinnedSocket();
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return createPinnedSocket();
        }

        private Socket createPinnedSocket() throws IOException {
            Socket plain = new Socket();
            boolean wrapped = false;
            try {
                plain.setSoTimeout(this.readTimeoutMs);
                plain.connect(new InetSocketAddress(this.pinnedAddress, this.expectedPort), this.connectTimeoutMs);
                SSLSocket tls = (SSLSocket) this.delegate.createSocket(plain, this.expectedHost, this.expectedPort, true);
                wrapped = true;
                return configureTlsSocket(tls);
            } finally {
                if (!wrapped) {
                    try {
                        plain.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }

        private SSLSocket configureTlsSocket(SSLSocket tls) throws IOException {
            tls.setSoTimeout(this.readTimeoutMs);
            SSLParameters params = tls.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            if (!isIpLiteral(this.expectedHost)) {
                params.setServerNames(List.of(new SNIHostName(this.expectedHost)));
            }
            tls.setSSLParameters(params);
            tls.startHandshake();
            return tls;
        }
    }

    private CompletableFuture<byte[]> downloadBytesAsync(URI safeUri, int maxBytes) {
        HttpRequest request = HttpRequest.newBuilder(safeUri)
                .timeout(REQUEST_TIMEOUT)
                .GET()
                .build();
        return httpClient().sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                .handle((response, error) -> {
                    if (error != null) {
                        Throwable cause = unwrapCause(error);
                        SkinMenuClient.LOGGER.warn("Texture download failed for {}: {}", redactUrl(safeUri), cause.getMessage());
                        throw new ApiException("Network error while loading skin.", cause);
                    }
                    return response;
                })
                .thenApplyAsync(response -> readStreamBytes(response.body(), response.statusCode(), safeUri, maxBytes, false), ioExecutor());
    }

    private static byte[] readStreamBytes(InputStream stream, int statusCode, URI safeUri, int maxBytes, boolean requirePngEarly) {
        if (statusCode < 200 || statusCode >= 300) {
            closeQuietly(stream);
            SkinMenuClient.LOGGER.warn("Texture download returned HTTP {} for {}", statusCode, redactUrl(safeUri));
            throw new ApiException("Failed to download skin (HTTP " + statusCode + ").", statusCode, false);
        }
        if (stream == null) {
            throw new ApiException("Failed to download skin (empty response).", statusCode, false);
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            long deadlineNanos = System.nanoTime() + REQUEST_TIMEOUT.toNanos();
            int total = 0;
            boolean headerChecked = !requirePngEarly;
            boolean ihdrChecked = !requirePngEarly;
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (System.nanoTime() - deadlineNanos > 0L) {
                    throw new ApiException("Download timed out while loading skin.", -1, false);
                }
                total += read;
                if (total > maxBytes) {
                    throw new ApiException("Skin file exceeds the size limit (" + formatLimitLabel(maxBytes) + ").", -1, false);
                }
                out.write(buffer, 0, read);
                if (!headerChecked && out.size() >= 8) {
                    if (!SkinImageUtils.hasPngHeader(out.toByteArray())) {
                        throw new ApiException("That link does not point to a valid PNG image.", -1, false);
                    }
                    headerChecked = true;
                }
                if (!ihdrChecked && out.size() >= 24) {
                    SkinImageUtils.validateSkinIhdr(out.toByteArray());
                    ihdrChecked = true;
                }
            }
            byte[] bytes = out.toByteArray();
            if (requirePngEarly) {
                SkinImageUtils.validateSkinIhdr(bytes);
            }
            return bytes;
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            String message = e.getMessage();
            if (requirePngEarly && message != null && (message.startsWith("Skin must be")
                    || message.startsWith("PNG ")
                    || message.startsWith("File is not a valid PNG"))) {
                throw new ApiException(message, e);
            }
            SkinMenuClient.LOGGER.warn("Failed reading texture stream for {}: {}", redactUrl(safeUri), message);
            throw new ApiException("Network error while loading skin.", e);
        }
    }

    private static String formatLimitLabel(int maxBytes) {
        if (maxBytes >= 1024 * 1024 && maxBytes % (1024 * 1024) == 0) {
            return (maxBytes / (1024 * 1024)) + " MB";
        }
        return maxBytes + " bytes";
    }

    private static String redactUrl(URI uri) {
        if (uri == null) {
            return "";
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null) {
            return "<invalid-url>";
        }
        int port = uri.getPort();
        String path = uri.getPath() == null ? "" : uri.getPath();
        return scheme + "://" + host + (port == -1 ? "" : ":" + port) + path;
    }

    private static String stripIpv6Brackets(String host) {
        if (host != null && host.length() >= 2 && host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static boolean isIpLiteral(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        if (host.indexOf(':') >= 0) {
            return true;
        }
        boolean digitsAndDots = true;
        for (int i = 0; i < host.length(); i++) {
            char ch = host.charAt(i);
            if (ch != '.' && (ch < '0' || ch > '9')) {
                digitsAndDots = false;
                break;
            }
        }
        return digitsAndDots;
    }

    private static boolean isRedirectStatus(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        try {
            in.close();
        } catch (IOException ignored) {
        }
    }

    private static ValidatedTarget normalizeAndValidateImportTarget(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new ApiException("Enter a direct link to a PNG skin file.", -1, false);
        }
        String candidate;
        if (rawUrl.regionMatches(true, 0, "https://", 0, 8)) {
            candidate = "https://" + rawUrl.substring(8);
        } else if (rawUrl.regionMatches(true, 0, "http://", 0, 7)) {
            candidate = "https://" + rawUrl.substring(7);
        } else if (SCHEME_PREFIX_PATTERN.matcher(rawUrl).matches()
                || UNSUPPORTED_COLON_SCHEME_PATTERN.matcher(rawUrl).matches()) {
            throw new ApiException("Unsupported link format. Only web links to PNG skin files are allowed.", -1, false);
        } else if (rawUrl.startsWith("//")) {
            candidate = "https:" + rawUrl;
        } else {
            candidate = "https://" + rawUrl;
        }
        return validatePublicHttpsTarget(candidate);
    }

    private static ValidatedTarget validatePublicHttpsTarget(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new ApiException("Enter a direct link to a PNG skin file.", -1, false);
        }
        URI parsed;
        try {
            parsed = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new ApiException("Enter a valid link to a PNG skin file.", -1, false);
        }
        String scheme = parsed.getScheme();
        if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
            throw new ApiException("Unsupported link format. Only secure web links are allowed.", -1, false);
        }
        if (parsed.getUserInfo() != null && !parsed.getUserInfo().isEmpty()) {
            throw new ApiException("Links with embedded credentials are not allowed.", -1, false);
        }
        int port = parsed.getPort();
        if (port != -1 && port != 443) {
            throw new ApiException("Only standard HTTPS links are allowed.", -1, false);
        }
        String host = parsed.getHost();
        if (host == null || host.isBlank()) {
            throw new ApiException("Enter a valid link with a host name.", -1, false);
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                throw new ApiException("Could not resolve host.", -1, false);
            }
            for (InetAddress addr : addresses) {
                if (isBlockedAddress(addr)) {
                    throw new ApiException("Local or private network links are not allowed.", -1, false);
                }
            }
            return new ValidatedTarget(parsed, addresses[0]);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("Could not resolve host. Check the link and try again.", e);
        }
    }

    private static boolean isBlockedAddress(InetAddress addr) {
        if (addr.isAnyLocalAddress() || addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress() || addr.isMulticastAddress()) {
            return true;
        }
        byte[] raw = addr.getAddress();
        if (addr instanceof Inet4Address || raw.length == 4) {
            return isBlockedIpv4(raw);
        }
        if (addr instanceof Inet6Address || raw.length == 16) {
            // Unique-local fc00::/7
            if ((raw[0] & 0xFE) == 0xFC) {
                return true;
            }
            // Discard-only 100::/64
            if (raw[0] == 0x01 && raw[1] == 0x00 && allZero(raw, 2, 8)) {
                return true;
            }
            // Teredo 2001::/32 and documentation 2001:db8::/32
            if (raw[0] == 0x20 && raw[1] == 0x01) {
                if (raw[2] == 0x00 && raw[3] == 0x00) {
                    return true;
                }
                if ((raw[2] & 0xFF) == 0x0D && (raw[3] & 0xFF) == 0xB8) {
                    return true;
                }
            }
            // 6to4 2002::/16
            if (raw[0] == 0x20 && raw[1] == 0x02) {
                return true;
            }
            // NAT64 well-known 64:ff9b::/96 and local-use 64:ff9b:1::/48
            if (raw[0] == 0x00 && raw[1] == 0x64 && (raw[2] & 0xFF) == 0xFF && (raw[3] & 0xFF) == 0x9B) {
                if ((allZero(raw, 4, 12)) || (raw[4] == 0x00 && raw[5] == 0x01)) {
                    return true;
                }
            }
            // IPv4-compatible IPv6 ::a.b.c.d (deprecated)
            if (allZero(raw, 0, 12)) {
                return true;
            }
            // IPv4-translated IPv6 ::ffff:0:0:0/96
            if (allZero(raw, 0, 8) && raw[8] == (byte) 0xFF && raw[9] == (byte) 0xFF && raw[10] == 0x00 && raw[11] == 0x00) {
                return true;
            }
            // Unwrap IPv4-mapped IPv6 ::ffff:0:0/96
            if (allZero(raw, 0, 10) && raw[10] == (byte) 0xFF && raw[11] == (byte) 0xFF) {
                byte[] v4 = new byte[]{raw[12], raw[13], raw[14], raw[15]};
                if (isBlockedIpv4(v4)) {
                    return true;
                }
                try {
                    InetAddress mapped = InetAddress.getByAddress(v4);
                    return mapped.isAnyLocalAddress() || mapped.isLoopbackAddress() || mapped.isLinkLocalAddress()
                            || mapped.isSiteLocalAddress() || mapped.isMulticastAddress();
                } catch (Exception e) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean allZero(byte[] raw, int start, int endExclusive) {
        for (int i = start; i < endExclusive; i++) {
            if (raw[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isBlockedIpv4(byte[] raw) {
        int b0 = raw[0] & 0xFF;
        int b1 = raw[1] & 0xFF;
        int b2 = raw[2] & 0xFF;
        if (b0 == 0 || b0 == 10 || b0 == 127 || b0 >= 224) {
            return true;
        }
        if (b0 == 100 && (b1 & 0xC0) == 64) {
            return true;
        }
        if (b0 == 169 && b1 == 254) {
            return true;
        }
        if (b0 == 172 && (b1 & 0xF0) == 16) {
            return true;
        }
        if (b0 == 192 && b1 == 168) {
            return true;
        }
        if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) {
            return true;
        }
        if (b0 == 198 && (b1 & 0xFE) == 18) {
            return true;
        }
        if (b0 == 198 && b1 == 51 && b2 == 100) {
            return true;
        }
        return b0 == 203 && b1 == 0 && b2 == 113;
    }

    private static SkinInfo parseSessionSkin(String sessionJson, String playerName) {
        try {
            JsonObject root = JsonParser.parseString(sessionJson).getAsJsonObject();
            if (!root.has("properties") || !root.get("properties").isJsonArray()) {
                throw new ApiException(playerName + " has no custom skin.", -1, false);
            }
            for (JsonElement element : root.getAsJsonArray("properties")) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject prop = element.getAsJsonObject();
                if (!"textures".equals(getString(prop, "name", ""))) {
                    continue;
                }
                String encoded = getString(prop, "value", "");
                String decoded = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
                JsonObject textureRoot = JsonParser.parseString(decoded).getAsJsonObject();
                if (!textureRoot.has("textures") || !textureRoot.get("textures").isJsonObject()) {
                    break;
                }
                JsonObject textures = textureRoot.getAsJsonObject("textures");
                if (!textures.has("SKIN") || !textures.get("SKIN").isJsonObject()) {
                    break;
                }
                JsonObject skin = textures.getAsJsonObject("SKIN");
                String url = getString(skin, "url", "");
                if (url.isBlank()) {
                    break;
                }
                String variant = "classic";
                if (skin.has("metadata") && skin.get("metadata").isJsonObject()) {
                    String model = getString(skin.getAsJsonObject("metadata"), "model", "classic");
                    if ("slim".equalsIgnoreCase(model)) {
                        variant = "slim";
                    }
                }
                return new SkinInfo("", url, variant, true);
            }
            throw new ApiException(playerName + " is using a default skin.", -1, false);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("Unexpected skin data from Mojang.", e);
        }
    }

    private static String deriveSkinNameFromUrl(URI uri) {
        String path = uri.getPath();
        if (path == null || path.isBlank()) {
            return "Imported Skin";
        }
        int slash = path.lastIndexOf('/');
        String segment = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = segment.lastIndexOf('.');
        String base = dot > 0 ? segment.substring(0, dot) : segment;
        String cleaned = base.replace('_', ' ').replace('-', ' ').trim();
        if (cleaned.isEmpty()) {
            return "Imported Skin";
        }
        return cleaned.length() > 48 ? cleaned.substring(0, 48).trim() : cleaned;
    }

    private static URI normalizeTextureUri(String rawUrl) {
        String normalized = SkinCache.normalizeTextureUrl(rawUrl);
        if (normalized == null) {
            throw new ApiException("Blocked invalid or unexpected texture URL.", -1, false);
        }
        return URI.create(normalized);
    }

    private CompletableFuture<TextResponse> sendStringAsync(HttpRequest request) {
        return httpClient().sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                .handle((response, error) -> {
                    if (error != null) {
                        Throwable cause = unwrapCause(error);
                        if (cause instanceof InterruptedException) {
                            throw new ApiException("Request interrupted.", cause);
                        }
                        throw new ApiException("Could not reach Minecraft services. Check your connection.", cause);
                    }
                    return response;
                })
                .thenApplyAsync(response -> {
                    byte[] bytes = readApiResponseBytes(response.body());
                    return new TextResponse(response.statusCode(), new String(bytes, StandardCharsets.UTF_8));
                }, ioExecutor());
    }

    private static byte[] readApiResponseBytes(InputStream stream) {
        if (stream == null) {
            return new byte[0];
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            long deadlineNanos = System.nanoTime() + REQUEST_TIMEOUT.toNanos();
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (System.nanoTime() - deadlineNanos > 0L) {
                    throw new ApiException("Request to Minecraft services timed out.", -1, false);
                }
                total += read;
                if (total > MAX_API_RESPONSE_BYTES) {
                    throw new ApiException("Unexpectedly large response from Minecraft services.", -1, false);
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw new ApiException("Could not reach Minecraft services. Check your connection.", e);
        }
    }

    public static boolean isOfflineError(Throwable error) {
        if (error == null) {
            return false;
        }
        Throwable current = unwrapCause(error);
        if (current instanceof ApiException api && api.isUnauthorized()) {
            return true;
        }
        while (current != null) {
            if (current instanceof IOException || current instanceof UnresolvedAddressException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    public static Throwable unwrapCause(Throwable error) {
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
