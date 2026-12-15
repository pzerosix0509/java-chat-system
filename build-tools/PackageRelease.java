import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.util.regex.Pattern;
import java.util.zip.*;

/** Run by the release Maven profile. Copy runtime jars intact, including JavaFX natives. */
class PackageRelease {
    public static void main(String[] args) throws Exception {
        Path application = Path.of(args[0]);
        Path target = application.getParent();
        Path dir = target.resolve("release");
        if (Files.exists(dir)) throw new IOException("Use clean package -Prelease to create a fresh distribution");
        Path lib = Files.createDirectories(dir.resolve("lib"));
        var paths = new ArrayList<String>();
        Files.copy(application, lib.resolve("chat-system.jar"));
        paths.add("lib/chat-system.jar");
        for (String entry : args[1].split(Pattern.quote(File.pathSeparator))) {
            Path dependency = Path.of(entry);
            if (Files.isDirectory(dependency)) continue; // target/classes is in the application jar
            Files.copy(dependency, lib.resolve(dependency.getFileName()));
            paths.add("lib/" + dependency.getFileName());
        }
        var git = new ProcessBuilder("git", "rev-parse", "HEAD").start();
        String commit = git.inputReader().readLine();
        if (git.waitFor() != 0 || commit == null) throw new IOException("Cannot identify Git revision");
        String version = args[2] + "-" + commit.substring(0, 12);
        for (String role : List.of("admin", "user", "server")) {
            var manifest = new Manifest();
            var headers = manifest.getMainAttributes();
            headers.putValue("Manifest-Version", "1.0");
            headers.putValue("Implementation-Version", version);
            headers.putValue("Main-Class", switch (role) {
                case "server" -> "com.chatapp.server.ServerMain";
                case "admin" -> "com.chatapp.launch.AdminLauncher";
                default -> "com.chatapp.launch.UserLauncher";
            });
            headers.putValue("Class-Path", String.join(" ", paths));
            try (var jar = new JarOutputStream(Files.newOutputStream(dir.resolve(role + ".jar")), manifest)) {
                // Entry points and resources are shared through the manifest class path.
            }
            String option = role.equals("server") ? " -Dapp.config=server.local.properties" : "";
            Files.writeString(dir.resolve("run-" + role + ".bat"),
                    "@echo off\r\nsetlocal\r\ncd /d \"%~dp0\"\r\n"
                    + "if not defined CHATAPP_JAVA set \"CHATAPP_JAVA=java\"\r\n"
                    + "\"%CHATAPP_JAVA%\"" + option + " -jar " + role + ".jar %*\r\n"
                    + "if errorlevel 1 (pause & exit /b 1)\r\n");
        }
        for (String file : List.of("config.properties", "server.example.properties", "README.md"))
            Files.copy(Path.of("release", file), dir.resolve(file));
        try (var jar = new JarFile(application.toFile())) {
            if (jar.stream().anyMatch(entry -> entry.getName().endsWith(".local.properties")
                    || entry.getName().equals(".env") || entry.getName().endsWith("/.env")))
                throw new IOException("Private configuration found in the application jar");
            try (var defaults = jar.getInputStream(jar.getJarEntry("config.properties"))) {
                checkDefaults(defaults);
            }
        }
        for (String sample : List.of("config.properties", "server.example.properties")) {
            try (var in = Files.newInputStream(dir.resolve(sample))) { checkDefaults(in); }
        }
        String platform = System.getProperty("os.name").replace(' ', '-') + "-" + System.getProperty("os.arch");
        Files.writeString(dir.resolve("VERSION.txt"), "Version=" + version + "\nCommit=" + commit
                + "\nPlatform=" + platform + "\nJava=21\n");
        Path archive = target.resolve("chat-" + version + "-" + platform + ".zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive)); var files = Files.walk(dir)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                zip.putNextEntry(new ZipEntry(dir.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, zip);
                zip.closeEntry();
            }
        }
        System.out.println("Release: " + archive);
    }

    private static void checkDefaults(InputStream stream) throws IOException {
        var values = new Properties();
        values.load(stream);
        for (String key : List.of("db.password", "mail.password", "llm.api.key", "security.reset.otp.secret"))
            if (!values.getProperty(key, "").isBlank()) throw new IOException("Remove private value for " + key);
    }
}
