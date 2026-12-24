package com.gtnhrts.rts.core.text;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/** Loads assets/gtnhrts/rtslang/&lt;locale&gt;/*.lang from filesystem or jar classpath roots. */
public final class ClasspathTextSource implements TextResourceSource {

    private static final String ROOT = "assets/gtnhrts/rtslang/";

    @Override
    public Map<String, String> loadAll(TextLocale locale) throws IOException {
        if (locale == null) {
            throw new IOException("TextLocale must not be null");
        }
        String base = ROOT + locale.code() + "/";
        TreeMap<String, String> files = new TreeMap<>();
        ClassLoader loader = ClasspathTextSource.class.getClassLoader();
        Enumeration<URL> roots = loader.getResources(base);
        while (roots.hasMoreElements()) {
            URL url = roots.nextElement();
            if ("file".equals(url.getProtocol())) {
                readDirectory(url, files);
            } else if ("jar".equals(url.getProtocol())) {
                readJar(url, base, files);
            }
        }
        return Collections.unmodifiableMap(files);
    }

    private static void readDirectory(URL rootUrl, Map<String, String> sink) throws IOException {
        Path directory;
        try {
            directory = Paths.get(rootUrl.toURI());
        } catch (URISyntaxException ex) {
            throw new IOException("Invalid rtslang directory URL", ex);
        }
        if (!Files.isDirectory(directory)) {
            return;
        }
        List<Path> fragments = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*.lang")) {
            for (Path path : stream) {
                if (Files.isRegularFile(path)) {
                    fragments.add(path);
                }
            }
        }
        Collections.sort(fragments, (left, right) ->
                left.getFileName().toString().compareTo(right.getFileName().toString()));
        for (Path path : fragments) {
            String name = path.getFileName().toString();
            if (!sink.containsKey(name)) {
                sink.put(name, decodeUtf8NoBom(Files.readAllBytes(path), name));
            }
        }
    }

    private static void readJar(URL url, String base, Map<String, String> sink) throws IOException {
        JarURLConnection connection = (JarURLConnection) url.openConnection();
        connection.setUseCaches(false);
        try (JarFile jar = connection.getJarFile()) {
            TreeMap<String, JarEntry> fragments = new TreeMap<>();
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!entry.isDirectory() && name.startsWith(base)) {
                    String fileName = name.substring(base.length());
                    if (fileName.endsWith(".lang") && fileName.indexOf('/') < 0) {
                        fragments.putIfAbsent(fileName, entry);
                    }
                }
            }
            for (Map.Entry<String, JarEntry> fragment : fragments.entrySet()) {
                String fileName = fragment.getKey();
                if (sink.containsKey(fileName)) {
                    continue;
                }
                try (InputStream input = jar.getInputStream(fragment.getValue())) {
                    sink.put(fileName, decodeUtf8NoBom(readAll(input), fileName));
                }
            }
        }
    }

    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    static String decodeUtf8NoBom(byte[] bytes, String fragmentName) throws IOException {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            throw new IOException("UTF-8 BOM is not allowed in rtslang fragment " + fragmentName);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new IOException("Invalid UTF-8 in rtslang fragment " + fragmentName, ex);
        }
    }
}
