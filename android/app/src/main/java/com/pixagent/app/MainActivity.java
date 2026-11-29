package com.pixagent.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PixAgent para Android: la interfaz de PixAgent en una app nativa.
 *
 * La IA y los documentos los hace el servidor de PixAgent, que puede estar en:
 *  - este mismo teléfono (Termux, instalado con instalar_android.sh) → http://127.0.0.1:8765/
 *  - tu PC con Windows en la misma wifi (iniciar.bat --lan) → la dirección que muestra junto al QR.
 * La app añade lo que una página web no puede: elegir el servidor y buscarlo en la red, cámara y
 * adjuntos, descargar los PDF y recibir fotos o PDF desde «Compartir» de la galería u otras apps.
 */
public class MainActivity extends Activity {
    private static final int REQ_ARCHIVOS = 1;
    private static final int REQ_CAMARA = 2;
    private static final int PUERTO = 8765;
    private static final String INICIO = "file:///android_asset/inicio.html";

    private WebView web;
    private SharedPreferences prefs;
    private ValueCallback<Uri[]> archivosCb;
    private Uri fotoUri;
    private Runnable trasPermisoCamara;
    private PermissionRequest permisoWeb;
    private Intent compartidoPendiente;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService fondo = Executors.newCachedThreadPool();

    // ------------------------------------------------------------------ ciclo de vida
    @Override
    protected void onCreate(Bundle estado) {
        super.onCreate(estado);
        prefs = getSharedPreferences("pixagent", MODE_PRIVATE);
        web = new WebView(this);
        setContentView(web);
        configurarWeb();
        if (estado != null && web.restoreState(estado) != null) return;
        if (!procesarCompartido(getIntent())) cargarServidor();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        procesarCompartido(intent);
    }

    @Override
    protected void onDestroy() {
        fondo.shutdownNow();
        web.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) {
            web.goBack();
            return;
        }
        String url = web.getUrl();
        if (url != null && url.startsWith(INICIO)) {
            super.onBackPressed();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("PixAgent")
                .setItems(new String[]{"Cambiar de servidor", "Salir"}, (d, i) -> {
                    if (i == 0) mostrarInicio(null);
                    else finish();
                })
                .show();
    }

    // ------------------------------------------------------------------ WebView
    private void configurarWeb() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setUserAgentString(s.getUserAgentString() + " PixAgentApp/0.1");
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.addJavascriptInterface(new Puente(), "PixAgentApp");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                String base = servidor();
                if (u.toString().startsWith("file:///android_asset/")) return false;
                if (base != null && Uri.parse(base).getAuthority() != null
                        && Uri.parse(base).getAuthority().equals(u.getAuthority())) return false;
                abrirFuera(u.toString());   // enlaces externos: en el navegador
                return true;
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame() && !req.getUrl().toString().startsWith("file:")) {
                    mostrarInicio("No pude conectar con " + req.getUrl().getAuthority() + " (" + err.getDescription() + ")");
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (archivosCb != null) archivosCb.onReceiveValue(null);
                archivosCb = cb;
                boolean multiple = p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE;
                boolean soloCamara = p.isCaptureEnabled();
                String[] tipos = p.getAcceptTypes();
                conPermisoCamara(() -> abrirSelector(tipos, multiple, soloCamara));
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest req) {   // cámara para mini apps (getUserMedia)
                ui.post(() -> {
                    if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        req.grant(req.getResources());
                    } else {
                        permisoWeb = req;
                        requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMARA);
                    }
                });
            }
        });

        web.setDownloadListener((url, agente, disposicion, mime, largo) -> descargar(url, agente, disposicion, mime));
    }

    private String servidor() {
        return prefs.getString("servidor", null);
    }

    private void cargarServidor() {
        String s = servidor();
        if (s == null) mostrarInicio(null);
        else web.loadUrl(s);
    }

    private void mostrarInicio(String error) {
        String frag = error == null ? "" : "#error=" + Uri.encode(error);
        web.loadUrl(INICIO + frag);
    }

    private void abrirFuera(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No hay una app para abrir: " + url, Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------ adjuntos y cámara
    private void conPermisoCamara(Runnable r) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            r.run();
        } else {
            trasPermisoCamara = r;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMARA);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permisos, int[] res) {
        boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        if (permisoWeb != null) {
            if (ok) permisoWeb.grant(permisoWeb.getResources());
            else permisoWeb.deny();
            permisoWeb = null;
        }
        if (trasPermisoCamara != null) {   // sin permiso igual se puede elegir de la galería
            Runnable r = trasPermisoCamara;
            trasPermisoCamara = null;
            r.run();
        }
    }

    private void abrirSelector(String[] tipos, boolean multiple, boolean soloCamara) {
        List<Intent> extras = new ArrayList<>();
        boolean aceptaImagen = tipos == null || tipos.length == 0 || String.join(",", tipos).trim().isEmpty()
                || String.join(",", tipos).contains("image");
        if (aceptaImagen && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            fotoUri = Uri.parse("content://com.pixagent.app.camara/foto_" + System.currentTimeMillis() + ".jpg");
            Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            cam.putExtra(MediaStore.EXTRA_OUTPUT, fotoUri);
            cam.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            cam.setClipData(ClipData.newRawUri("foto", fotoUri));
            if (cam.resolveActivity(getPackageManager()) != null) extras.add(cam);
            else fotoUri = null;
        } else {
            fotoUri = null;
        }
        if (soloCamara && !extras.isEmpty()) {
            lanzar(extras.get(0));
            return;
        }
        Intent elegir = new Intent(Intent.ACTION_GET_CONTENT);
        elegir.addCategory(Intent.CATEGORY_OPENABLE);
        List<String> mimes = new ArrayList<>();
        if (tipos != null) {
            for (String t : tipos) {
                for (String x : t.split(",")) {
                    x = x.trim();
                    if (x.isEmpty()) continue;
                    if (x.startsWith(".")) {
                        String m = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(x.substring(1));
                        if (m != null) mimes.add(m);
                    } else {
                        mimes.add(x);
                    }
                }
            }
        }
        elegir.setType("*/*");
        if (!mimes.isEmpty()) elegir.putExtra(Intent.EXTRA_MIME_TYPES, mimes.toArray(new String[0]));
        elegir.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple);
        Intent chooser = Intent.createChooser(elegir, "Adjuntar");
        if (!extras.isEmpty()) chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, extras.toArray(new Intent[0]));
        lanzar(chooser);
    }

    private void lanzar(Intent i) {
        try {
            startActivityForResult(i, REQ_ARCHIVOS);
        } catch (ActivityNotFoundException e) {
            if (archivosCb != null) archivosCb.onReceiveValue(null);
            archivosCb = null;
            Toast.makeText(this, "No hay una app para elegir archivos", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int code, int res, Intent data) {
        super.onActivityResult(code, res, data);
        if (code != REQ_ARCHIVOS || archivosCb == null) return;
        Uri[] out = null;
        if (res == RESULT_OK) {
            if (data != null && data.getClipData() != null && data.getData() == null
                    && !(fotoUri != null && data.getClipData().getItemAt(0).getUri().equals(fotoUri))) {
                ClipData c = data.getClipData();
                out = new Uri[c.getItemCount()];
                for (int i = 0; i < c.getItemCount(); i++) out[i] = c.getItemAt(i).getUri();
            } else if (data != null && data.getData() != null) {
                out = new Uri[]{data.getData()};
            } else if (fotoUri != null && CamaraProvider.existe(this, fotoUri)) {
                out = new Uri[]{fotoUri};   // la cámara guardó la foto donde le dijimos
            }
        }
        archivosCb.onReceiveValue(out);
        archivosCb = null;
    }

    // ------------------------------------------------------------------ descargas (PDF, imágenes…)
    private void descargar(String url, String agente, String disposicion, String mime) {
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            Toast.makeText(this, "Usa «Compartir» o abre el archivo desde la Biblioteca para guardarlo", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            String nombre = URLUtil.guessFileName(url, disposicion, mime);
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            r.setMimeType(mime);
            r.addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url));
            r.addRequestHeader("User-Agent", agente);
            String tok = token();
            if (tok != null) r.addRequestHeader("Authorization", "Bearer " + tok);
            r.setTitle(nombre);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "PixAgent/" + nombre);
            ((DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE)).enqueue(r);
            Toast.makeText(this, "Descargando " + nombre + " en Descargas/PixAgent", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            abrirFuera(url);
        }
    }

    private String token() {
        String s = servidor();
        return s == null ? null : Uri.parse(s).getQueryParameter("token");
    }

    private static String base(String url) {
        Uri u = Uri.parse(url);
        return u.getScheme() + "://" + u.getAuthority() + "/";
    }

    // ------------------------------------------------------------------ «Compartir» hacia PixAgent
    private boolean procesarCompartido(Intent intent) {
        if (intent == null) return false;
        String a = intent.getAction();
        if (!Intent.ACTION_SEND.equals(a) && !Intent.ACTION_SEND_MULTIPLE.equals(a)) return false;
        if (servidor() == null) {
            compartidoPendiente = intent;
            mostrarInicio("Primero conecta con tu servidor de PixAgent; después enviaré lo que compartiste.");
            return true;
        }
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(a)) {
            Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else {
            ArrayList<Uri> l = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (l != null) uris.addAll(l);
        }
        String texto = intent.getStringExtra(Intent.EXTRA_TEXT);
        Toast.makeText(this, "Enviando a PixAgent…", Toast.LENGTH_SHORT).show();
        String srv = servidor();
        fondo.execute(() -> {
            String error = enviarCompartido(srv, uris, texto);
            ui.post(() -> {
                if (error != null) Toast.makeText(this, error, Toast.LENGTH_LONG).show();
                String t = token();
                web.loadUrl(base(srv) + "?shared=1" + (t != null ? "&token=" + Uri.encode(t) : ""));
            });
        });
        return true;
    }

    private String enviarCompartido(String srv, List<Uri> uris, String texto) {
        String borde = "----pixagent" + UUID.randomUUID();
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(base(srv) + "share-target").openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(120000);
            c.setDoOutput(true);
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + borde);
            String tok = token();
            if (tok != null) c.setRequestProperty("Authorization", "Bearer " + tok);
            String cookie = CookieManager.getInstance().getCookie(base(srv));
            if (cookie != null) c.setRequestProperty("Cookie", cookie);
            c.setChunkedStreamingMode(64 * 1024);
            try (OutputStream o = c.getOutputStream()) {
                for (Uri u : uris) {
                    String nombre = nombreDe(u);
                    String mime = getContentResolver().getType(u);
                    o.write(("--" + borde + "\r\nContent-Disposition: form-data; name=\"files\"; filename=\""
                            + nombre.replace("\"", "") + "\"\r\nContent-Type: " + (mime == null ? "application/octet-stream" : mime)
                            + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                    try (InputStream in = getContentResolver().openInputStream(u)) {
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while (in != null && (n = in.read(buf)) > 0) o.write(buf, 0, n);
                    }
                    o.write("\r\n".getBytes(StandardCharsets.UTF_8));
                }
                if (texto != null && !texto.isEmpty()) {
                    o.write(("--" + borde + "\r\nContent-Disposition: form-data; name=\"text\"\r\n\r\n" + texto + "\r\n")
                            .getBytes(StandardCharsets.UTF_8));
                }
                o.write(("--" + borde + "--\r\n").getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            c.disconnect();
            if (code >= 400) return "El servidor rechazó el envío (" + code + "). ¿Necesita token?";
            return null;
        } catch (Exception e) {
            return "No se pudo enviar: " + e.getMessage();
        }
    }

    private String nombreDe(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) {
        }
        String s = u.getLastPathSegment();
        return s == null ? "archivo" : s;
    }

    // ------------------------------------------------------------------ conexión y búsqueda del servidor
    /** Devuelve null si en esa dirección responde un servidor de PixAgent; si no, el motivo. */
    static String probar(String url, int timeoutMs) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(base(url) + "manifest.webmanifest").openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs * 3);
            int code = c.getResponseCode();
            if (code != 200) return "respondió " + code;
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0 && b.size() < 65536) b.write(buf, 0, n);
            }
            return b.toString("UTF-8").contains("PixAgent") ? null : "no es un servidor de PixAgent";
        } catch (Exception e) {
            return "no responde";
        }
    }

    static String normalizar(String s) {
        s = s.trim();
        if (s.isEmpty()) return null;
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        Uri u = Uri.parse(s);
        if (u.getHost() == null) return null;
        String auth = u.getPort() == -1 ? u.getHost() + ":" + PUERTO : u.getAuthority();
        String q = u.getQuery();
        return u.getScheme() + "://" + auth + "/" + (q != null ? "?" + q : "");
    }

    private void js(String codigo) {
        ui.post(() -> web.evaluateJavascript(codigo, null));
    }

    private static String q(String s) {
        return JSONObject.quote(s == null ? "" : s);
    }

    /** Puente para la pantalla de inicio (assets/inicio.html). */
    private class Puente {
        @JavascriptInterface
        public String servidorActual() {
            String s = servidor();
            return s == null ? "" : s;
        }

        @JavascriptInterface
        public void conectar(String direccion) {
            String url = normalizar(direccion);
            if (url == null) {
                js("window.resultado(false," + q("Escribe una dirección, por ejemplo 192.168.1.20:8765") + ")");
                return;
            }
            fondo.execute(() -> {
                String err = probar(url, 2500);
                if (err != null) {
                    js("window.resultado(false," + q("En " + Uri.parse(url).getAuthority() + " " + err
                            + ". ¿Está abierto PixAgent y en la misma wifi?") + ")");
                    return;
                }
                prefs.edit().putString("servidor", url).apply();
                ui.post(() -> {
                    if (compartidoPendiente != null) {
                        Intent i = compartidoPendiente;
                        compartidoPendiente = null;
                        procesarCompartido(i);
                    } else {
                        web.clearHistory();
                        web.loadUrl(url);
                    }
                });
            });
        }

        @JavascriptInterface
        public void buscar() {
            fondo.execute(() -> {
                List<String> candidatos = new ArrayList<>();
                candidatos.add("127.0.0.1");
                for (String red : redesLocales()) for (int i = 1; i < 255; i++) candidatos.add(red + i);
                ExecutorService pool = Executors.newFixedThreadPool(48);
                AtomicInteger hallados = new AtomicInteger();
                for (String ip : candidatos) {
                    pool.execute(() -> {
                        String url = "http://" + ip + ":" + PUERTO + "/";
                        if (probar(url, 450) == null) {
                            hallados.incrementAndGet();
                            js("window.encontrado(" + q(url) + "," + q(ip.equals("127.0.0.1") ? "Este teléfono (Termux)" : ip) + ")");
                        }
                    });
                }
                pool.shutdown();
                try {
                    pool.awaitTermination(25, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                js("window.busquedaTerminada(" + hallados.get() + ")");
            });
        }

        @JavascriptInterface
        public void copiar(String texto) {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("PixAgent", texto));
            ui.post(() -> Toast.makeText(MainActivity.this, "Copiado", Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public boolean hayTermux() {
            return getPackageManager().getLaunchIntentForPackage("com.termux") != null;
        }

        @JavascriptInterface
        public void abrirTermux() {
            Intent i = getPackageManager().getLaunchIntentForPackage("com.termux");
            if (i != null) startActivity(i);
            else abrirFuera("https://f-droid.org/packages/com.termux/");
        }

        @JavascriptInterface
        public void abrir(String url) {
            abrirFuera(url);
        }
    }

    /** Prefijos «a.b.c.» de las redes IPv4 privadas del teléfono (wifi o punto de acceso). */
    static List<String> redesLocales() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        String ip = a.getHostAddress();
                        String pre = ip.substring(0, ip.lastIndexOf('.') + 1);
                        if (!out.contains(pre)) out.add(pre);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }
}
