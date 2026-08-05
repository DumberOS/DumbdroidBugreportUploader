package eu.dumbdroid.bugreportuploader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemProperties;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

public class BugreportUploadService extends Service {
    static final String ACTION_UPLOAD = "eu.dumbdroid.bugreportuploader.action.UPLOAD";
    static final String ACTION_STATUS = "eu.dumbdroid.bugreportuploader.action.STATUS";
    static final String ACTION_RESULT = "eu.dumbdroid.bugreportuploader.action.RESULT";
    static final String EXTRA_MESSAGE = "message";
    static final String EXTRA_EMAIL = "email";
    static final String EXTRA_ISSUE = "issue";
    static final String EXTRA_SUBJECT = "subject";
    static final String EXTRA_SUCCESS = "success";
    static final String EXTRA_TEXT = "text";
    static final String EXTRA_URIS = "uris";

    private static final String TAG = "DumbBugreportUpload";
    private static final String CHANNEL_ID = "bugreport_uploads";
    private static final int NOTIFICATION_ID = 3201;
    private static final String DEVICE_MODEL_PROPERTY = "ro.product.vendor.model";
    private static final String UPLOAD_BASE_URL = "https://95.216.188.79/upload";
    private static final String UPLOAD_HOST = "95.216.188.79";
    private static final String AUTH_HEADER_VALUE = "Basic "
            + Base64.encodeToString(
                    "uploader:wxTTNa0zqqBejvsqKSZ3mBIgoaO4AY6qyWHS5P/JBo41"
                            .getBytes(StandardCharsets.UTF_8),
                    Base64.NO_WRAP);
    private static final String CERTIFICATE_SHA256 =
            "BC:4D:31:0E:55:E3:85:FE:86:75:5A:AE:92:2E:B5:77:8C:88:47:D9:F0:52:49:DE:24:6E:52:B3:51:DB:D4:B2";
    private static final HostnameVerifier HOSTNAME_VERIFIER =
            (hostname, session) -> UPLOAD_HOST.equals(hostname);

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();

    static Intent createIntent(android.content.Context context, ArrayList<Uri> attachments,
            String subject, String text, String issue, String email) {
        final Intent intent = new Intent(context, BugreportUploadService.class);
        intent.setAction(ACTION_UPLOAD);
        intent.putParcelableArrayListExtra(EXTRA_URIS, attachments);
        intent.putExtra(EXTRA_ISSUE, issue);
        intent.putExtra(EXTRA_EMAIL, email);
        intent.putExtra(EXTRA_SUBJECT, subject);
        intent.putExtra(EXTRA_TEXT, text);
        return intent;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !ACTION_UPLOAD.equals(intent.getAction())) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        final ArrayList<Uri> attachments = intent.getParcelableArrayListExtra(EXTRA_URIS,
                Uri.class);
        if (attachments == null || attachments.isEmpty()) {
            final String message = getString(R.string.upload_error_missing_attachments);
            publishResult(false, message);
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        final String subject = intent.getStringExtra(EXTRA_SUBJECT);
        final String text = intent.getStringExtra(EXTRA_TEXT);
        final String issue = intent.getStringExtra(EXTRA_ISSUE);
        final String email = intent.getStringExtra(EXTRA_EMAIL);
        startForeground(NOTIFICATION_ID,
                buildNotification(getString(R.string.upload_notification_in_progress),
                        getString(R.string.upload_status_preparing), true));
        mExecutor.execute(() -> handleUpload(startId, attachments, subject, text, issue, email));
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void handleUpload(int startId, ArrayList<Uri> attachments, String subject,
            String text, String issue, String email) {
        UploadResult result;
        try {
            result = uploadBundle(attachments, subject, text, issue, email);
        } catch (Exception e) {
            Log.e(TAG, "Bugreport upload failed", e);
            result = new UploadResult(false, defaultErrorMessage(e));
        }

        stopForeground(STOP_FOREGROUND_DETACH);
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID,
                buildNotification(
                        getString(result.success ? R.string.upload_notification_complete
                                : R.string.upload_notification_failed),
                        result.message,
                        false));
        publishResult(result.success, result.message);
        stopSelf(startId);
    }

    private UploadResult uploadBundle(ArrayList<Uri> attachments, String subject, String text,
            String issue, String email) throws IOException, GeneralSecurityException {
        sendStatus(getString(R.string.upload_status_connecting));

        final String uploadName = buildUploadName();
        final URL uploadUrl = new URL(UPLOAD_BASE_URL + "/" + uploadName);
        final HttpsURLConnection connection = (HttpsURLConnection) uploadUrl.openConnection();
        connection.setSSLSocketFactory(buildSocketFactory());
        connection.setHostnameVerifier(HOSTNAME_VERIFIER);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod("PUT");
        connection.setDoOutput(true);
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(0);
        connection.setChunkedStreamingMode(256 * 1024);
        connection.setRequestProperty("Authorization", AUTH_HEADER_VALUE);
        connection.setRequestProperty("Content-Type", "application/zip");
        connection.setRequestProperty("User-Agent", "DumbdroidBugreportUploader/1");

        final Set<String> usedNames = new HashSet<>();
        try (ZipOutputStream zipOutputStream = new ZipOutputStream(connection.getOutputStream())) {
            zipOutputStream.setLevel(Deflater.NO_COMPRESSION);
            writeMetadataEntry(zipOutputStream, attachments, subject, text, issue, email);

            for (int i = 0; i < attachments.size(); i++) {
                final Uri uri = attachments.get(i);
                final String entryName = makeUniqueEntryName(sanitizeEntryName(
                        resolveDisplayName(uri, i)), usedNames);
                sendStatus(getString(R.string.upload_status_file, entryName));
                writeAttachment(zipOutputStream, uri, entryName);
            }
        }

        final int responseCode = connection.getResponseCode();
        if (responseCode >= 200 && responseCode < 300) {
            return new UploadResult(true, getString(R.string.upload_status_complete));
        }

        final String responseBody = readResponseBody(connection);
        if (TextUtils.isEmpty(responseBody)) {
            return new UploadResult(false, getString(R.string.upload_error_http, responseCode));
        }
        return new UploadResult(false,
                getString(R.string.upload_error_http_with_message, responseCode, responseBody));
    }

    private void writeMetadataEntry(ZipOutputStream zipOutputStream, ArrayList<Uri> attachments,
            String subject, String text, String issue, String email) throws IOException {
        final ZipEntry entry = new ZipEntry("metadata.txt");
        zipOutputStream.putNextEntry(entry);
        final StringBuilder builder = new StringBuilder();
        builder.append("shared_at=").append(new Date()).append('\n');
        builder.append("device=").append(getDeviceName()).append('\n');
        builder.append("fingerprint=").append(Build.FINGERPRINT).append('\n');
        builder.append("subject=").append(nullToEmpty(subject)).append('\n');
        builder.append("text=").append(nullToEmpty(text)).append('\n');
        builder.append("user_issue=").append(nullToEmpty(issue)).append('\n');
        builder.append("user_email=").append(nullToEmpty(email)).append('\n');
        builder.append("attachment_count=").append(attachments.size()).append('\n');
        zipOutputStream.write(builder.toString().getBytes(StandardCharsets.UTF_8));
        zipOutputStream.closeEntry();
    }

    private void writeAttachment(ZipOutputStream zipOutputStream, Uri uri, String entryName)
            throws IOException {
        final ZipEntry entry = new ZipEntry("attachments/" + entryName);
        zipOutputStream.putNextEntry(entry);
        try (InputStream inputStream = getContentResolver().openInputStream(uri)) {
            if (inputStream == null) {
                throw new IOException("Could not open shared bugreport URI: " + uri);
            }
            try (BufferedInputStream bufferedInputStream = new BufferedInputStream(inputStream)) {
                final byte[] buffer = new byte[256 * 1024];
                int read;
                while ((read = bufferedInputStream.read(buffer)) != -1) {
                    zipOutputStream.write(buffer, 0, read);
                }
            }
        }
        zipOutputStream.closeEntry();
    }

    private void sendStatus(String message) {
        final NotificationManager notificationManager = getSystemService(NotificationManager.class);
        notificationManager.notify(NOTIFICATION_ID,
                buildNotification(getString(R.string.upload_notification_in_progress), message,
                        true));

        final Intent intent = new Intent(ACTION_STATUS);
        intent.setPackage(getPackageName());
        intent.putExtra(EXTRA_MESSAGE, message);
        sendBroadcast(intent);
    }

    private void publishResult(boolean success, String message) {
        final Intent intent = new Intent(ACTION_RESULT);
        intent.setPackage(getPackageName());
        intent.putExtra(EXTRA_SUCCESS, success);
        intent.putExtra(EXTRA_MESSAGE, message);
        sendBroadcast(intent);
    }

    private Notification buildNotification(String title, String text, boolean ongoing) {
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(ongoing)
                .setOnlyAlertOnce(true)
                .setAutoCancel(!ongoing)
                .build();
    }

    private void createNotificationChannel() {
        final NotificationManager notificationManager = getSystemService(NotificationManager.class);
        if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) {
            return;
        }
        final NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.upload_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW);
        notificationManager.createNotificationChannel(channel);
    }

    private SSLSocketFactory buildSocketFactory() throws GeneralSecurityException {
        final SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, new TrustManager[] { new FingerprintTrustManager() },
                new SecureRandom());
        return sslContext.getSocketFactory();
    }

    private String resolveDisplayName(Uri uri, int index) {
        String displayName = null;
        final ContentResolver resolver = getContentResolver();
        try (Cursor cursor = resolver.query(uri, new String[] { OpenableColumns.DISPLAY_NAME },
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                displayName = cursor.getString(0);
            }
        }
        if (!TextUtils.isEmpty(displayName)) {
            return displayName;
        }
        final String lastSegment = uri.getLastPathSegment();
        if (!TextUtils.isEmpty(lastSegment)) {
            return lastSegment;
        }
        return "attachment-" + (index + 1);
    }

    private static String makeUniqueEntryName(String candidate, Set<String> usedNames) {
        String unique = candidate;
        int suffix = 2;
        while (!usedNames.add(unique)) {
            final int dot = candidate.lastIndexOf('.');
            if (dot <= 0) {
                unique = candidate + "-" + suffix;
            } else {
                unique = candidate.substring(0, dot) + "-" + suffix + candidate.substring(dot);
            }
            suffix++;
        }
        return unique;
    }

    private static String sanitizeEntryName(String rawName) {
        final String baseName = rawName.replace('\\', '/')
                .substring(rawName.replace('\\', '/').lastIndexOf('/') + 1);
        final StringBuilder sanitized = new StringBuilder(baseName.length());
        for (int i = 0; i < baseName.length(); i++) {
            final char c = baseName.charAt(i);
            if ((c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == '_'
                    || c == '-') {
                sanitized.append(c);
            } else {
                sanitized.append('_');
            }
        }
        if (sanitized.length() == 0) {
            return "attachment";
        }
        return sanitized.toString();
    }

    private static String buildUploadName() {
        final String timestamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new Date());
        final String suffix = UUID.randomUUID().toString().substring(0, 8);
        return "bugreport-" + timestamp + "-" + suffix + ".zip";
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String getDeviceName() {
        return SystemProperties.get(DEVICE_MODEL_PROPERTY, Build.MODEL);
    }

    private static String readResponseBody(HttpsURLConnection connection) {
        final InputStream stream;
        try {
            stream = connection.getErrorStream() != null
                    ? connection.getErrorStream()
                    : connection.getInputStream();
        } catch (IOException e) {
            return "";
        }
        if (stream == null) {
            return "";
        }

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            final StringBuilder builder = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null && builder.length() < 512) {
                if (builder.length() > 0) {
                    builder.append(' ');
                }
                builder.append(line.trim());
            }
            return builder.toString().trim();
        } catch (IOException e) {
            return "";
        }
    }

    private String defaultErrorMessage(Exception exception) {
        final String message = exception.getMessage();
        if (!TextUtils.isEmpty(message)) {
            return message;
        }
        return getString(R.string.upload_error_generic);
    }

    private static final class UploadResult {
        final boolean success;
        final String message;

        UploadResult(boolean success, String message) {
            this.success = success;
            this.message = message;
        }
    }

    private static final class FingerprintTrustManager implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType)
                throws CertificateException {
            throw new CertificateException("Client certificates are not supported");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType)
                throws CertificateException {
            if (chain == null || chain.length == 0) {
                throw new CertificateException("Missing server certificate chain");
            }

            final X509Certificate serverCertificate = chain[0];
            serverCertificate.checkValidity();
            final String actualFingerprint = sha256(serverCertificate);
            if (!CERTIFICATE_SHA256.equalsIgnoreCase(actualFingerprint)) {
                throw new CertificateException("Unexpected server certificate");
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }

        private static String sha256(X509Certificate certificate) throws CertificateException {
            try {
                final byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(certificate.getEncoded());
                return toHexFingerprint(digest);
            } catch (NoSuchAlgorithmException | CertificateEncodingException e) {
                throw new CertificateException("Could not hash server certificate", e);
            }
        }

        private static String toHexFingerprint(byte[] digest) {
            final StringBuilder builder = new StringBuilder(digest.length * 3 - 1);
            for (int i = 0; i < digest.length; i++) {
                if (i > 0) {
                    builder.append(':');
                }
                final int value = digest[i] & 0xff;
                if (value < 0x10) {
                    builder.append('0');
                }
                builder.append(Integer.toHexString(value).toUpperCase(Locale.US));
            }
            return builder.toString();
        }
    }
}
