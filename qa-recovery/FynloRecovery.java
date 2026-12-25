// Use Java 17 or newer on the original development laptop. No third-party dependencies.
// adb is used only to list devices, locate the installed APK and copy its base APK.
// The signing key stays on this computer. This utility has no install or database command.
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Stream;

public class FynloRecovery {
    private static final String EXPECTED = "d654a9e385f6ac4fc6e10f7a707d5ef53078108f3bb46a69c9f1b937be7d58a4";
    private static final String NAME = "Fynlo-3.3.45";
    private static final String PROJECT = "com-example-cashmemo-37d57";
    private static final String FIREBASE_APP = "1:1016532477819:android:cf5158f47e54b208a43fde";
    private static final String EXE = System.getProperty("os.name").startsWith("Windows") ? ".exe" : "";
    private static final Path HOME = Path.of(System.getProperty("user.home"));
    private static final Path JAVA = Path.of(System.getProperty("java.home"),"bin","java"+EXE);
    private static Path adb, aapt, signer;
    private static String device;
    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
    private static String run(String error, String... args) throws Exception {
        Process p = new ProcessBuilder(args).redirectErrorStream(true).start();
        p.getOutputStream().close();
        String output;
        try (var in = p.getInputStream()) { output = new String(in.readAllBytes(),StandardCharsets.UTF_8); }
        require(p.waitFor() == 0, error);
        return output;
    }
    private static void sdk() throws Exception {
        List<Path> roots = new ArrayList<>();
        for (String name : List.of("ANDROID_HOME","ANDROID_SDK_ROOT")) {
            String dir = System.getenv(name);
            if (dir != null && !dir.isBlank()) roots.add(Path.of(dir));
        }
        if (System.getenv("LOCALAPPDATA") != null) roots.add(Path.of(System.getenv("LOCALAPPDATA"),"Android","Sdk"));
        roots.add(HOME.resolve("Library/Android/sdk"));
        roots.add(HOME.resolve("Android/Sdk"));
        for (var root : roots) {
            adb = root.resolve("platform-tools/adb"+EXE);
            if (!Files.isRegularFile(adb) || !Files.isDirectory(root.resolve("build-tools"))) continue;
            try (var dirs = Files.list(root.resolve("build-tools"))) {
                var tools = dirs.filter(t -> t.getFileName().toString().matches("[0-9]+[.][0-9]+[.][0-9]+"))
                        .sorted(Comparator.comparing((Path p) -> Runtime.Version.parse(p.getFileName().toString().replaceFirst("([.]0)+$",""))).reversed()).toList();
                for (Path t : tools) {
                    aapt = t.resolve("aapt"+EXE);
                    signer = t.resolve("lib/apksigner.jar");
                    if (Files.isRegularFile(aapt) && Files.isRegularFile(signer)) return;
                }
            }
        }
        throw new IllegalStateException("Android SDK not found. Use the original laptop with Android SDK Platform-Tools and Build-Tools installed. Check ANDROID_HOME.");
    }
    private static String digest(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }
    private static String certificate(Path apk) throws Exception {
        String out = run("APK signature verification failed.",JAVA.toString(),"-jar",signer.toString(),"verify","--print-certs",apk.toString());
        // The SDK changes the signer prefix between signature schemes and releases.
        // Accept only a verified signer certificate fingerprint, never a public-key digest.
        Matcher m = Pattern.compile("(?im)^[^\\r\\n]*?signer[^\\r\\n]*?certificate SHA-256 digest:[ \\t]*([a-f0-9]{64})[ \\t]*$").matcher(out);
        require(m.find(),"No verified Android signing certificate.");
        String cert = m.group(1).toLowerCase(Locale.ROOT);
        while (m.find()) require(cert.equalsIgnoreCase(m.group(1)),"Multiple APK signers. Review the original signing configuration.");
        return cert;
    }
    private static int inspect(Path apk, boolean update) throws Exception {
        String info = run("Cannot read Android package metadata.",aapt.toString(),"dump","badging",apk.toString());
        Matcher m = Pattern.compile("package: name='app[.]fynlo' versionCode='([0-9]+)' versionName='([^']+)'").matcher(info);
        require(m.find(),"The package is not the original app.fynlo.");
        int code = Integer.parseInt(m.group(1));
        System.out.println((update ? "Recovery" : "Installed app")+"   "+m.group(2)+"   build "+code);
        require(info.contains("application-debuggable"),"The installed build needs its original release signing workflow. This kit is for prodDebug only.");
        require(info.contains("android.permission.INTERNET"),"Missing internet permission.");
        if (update) require(code==288 && m.group(2).equals("3.3.45"),"Unexpected update version.");
        else require((code==279 && m.group(2).equals("3.3.39")) || (code==287 && m.group(2).equals("3.3.44")),
                "This kit supports only Fynlo 3.3.39 (279) or 3.3.44 (287). Keep the existing app installed.");
        try (var z = new java.util.zip.ZipFile(apk.toFile())) {
            var e = z.getEntry("resources.arsc");
            require(e != null && e.getSize() > 0 && e.getSize() < 67108864, "Cannot check app resources.");
            byte[] data;
            try (var stream = z.getInputStream(e)) { data = stream.readAllBytes(); }
            String resources = new String(data,StandardCharsets.ISO_8859_1);
            if (!resources.contains(PROJECT)) resources = new String(data,StandardCharsets.UTF_16LE);
            require(resources.contains(PROJECT) && resources.contains(FIREBASE_APP),"Firebase project or Android registration does not match. Check the installed edition.");
        }
        return code;
    }
    private static void copyInstalled(Path target) throws Exception {
        String list = run("Cannot start Android Platform-Tools.",adb.toString(),"devices");
        var devices = list.lines().filter(s -> s.matches("^\\S+\\s+(device|unauthorized|offline|recovery|sideload|bootloader)\\s*$")).toList();
        require(devices.size()==1 && devices.get(0).trim().endsWith("device"),"Connect one unlocked Android device by USB. Enable USB debugging, approve this laptop and close any running emulators.");
        device = devices.get(0).split("\\s+")[0];
        String error = "Original Fynlo was not found. Leave the installed app in place.";
        String out = run(error,adb.toString(),"-s",device,"shell","pm","path","app.fynlo");
        List<String> paths = out.lines().map(String::trim).filter(s -> s.startsWith("package:/data/app/") && s.endsWith(".apk")).toList();
        require(paths.size()==1 && paths.get(0).endsWith("/base.apk"),"Expected a single original Fynlo APK. A split or different installation requires separate review.");
        String base = paths.get(0).substring(8);
        require(!base.contains(".."),"Unexpected package path.");
        run("Android did not allow the installed APK to be read. Keep the existing installation.",adb.toString(),"-s",device,"pull",base,target.toString());
    }
    private static Path key(String installedSigner) throws Exception {
        Set<Path> keys = new LinkedHashSet<>();
        String user = System.getenv("ANDROID_USER_HOME");
        if (user!=null && !user.isBlank()) keys.add(Path.of(user,"debug.keystore"));
        keys.add(HOME.resolve(".android/debug.keystore"));
        String sdkHome = System.getenv("ANDROID_SDK_HOME");
        if (sdkHome!=null && !sdkHome.isBlank()) keys.add(Path.of(sdkHome,".android","debug.keystore"));
        keys.add(HOME.resolve(".config/.android/debug.keystore"));
        keys.add(HOME.resolve(".config/android/debug.keystore"));
        keys.add(HOME.resolve("Library/Application Support/.android/debug.keystore"));
        for (String name : List.of("XDG_CONFIG_HOME","APPDATA","LOCALAPPDATA")) {
            String dir = System.getenv(name);
            if (dir!=null && !dir.isBlank()) keys.add(Path.of(dir,".android","debug.keystore"));
        }
        for (Path file : keys) {
            if (!Files.isRegularFile(file)) continue;
            try {
                KeyStore ks = KeyStore.getInstance(file.toFile(),"android".toCharArray());
                var cert = ks.getCertificate("androiddebugkey");
                if (cert!=null && ks.isKeyEntry("androiddebugkey") && digest(cert.getEncoded()).equals(installedSigner)) return file;
            } catch (GeneralSecurityException | java.io.IOException ignored) { }
        }
        throw new IllegalStateException("No matching Android debug signing key. Use the original laptop and Windows account. Do not uninstall Fynlo, replace its key or send anyone a keystore.");
    }
    private static void prepare(Path tmp) throws Exception {
        Path input = Path.of(NAME+".unsigned"), output = Path.of(NAME+"-Recovery.apk");
        require(!Files.exists(output,LinkOption.NOFOLLOW_LINKS),"An output APK already exists. Extract the kit into a fresh folder.");
        require(Files.isRegularFile(input),"Extract the entire ZIP into one folder before running.");
        Path copy = Files.copy(input,tmp.resolve("candidate.apk"));
        require(EXPECTED.equals(digest(Files.readAllBytes(copy))),"The recovery file failed its integrity check. Use the original ZIP.");
        sdk();
        inspect(copy,true);
        Path current=tmp.resolve("installed.apk");
        System.out.println("Reading only the installed program file. No phone records will be copied.");
        copyInstalled(current);
        int from = inspect(current,false);
        String installed = certificate(current);
        System.out.println("Both packages contain the same Firebase project and Android app ID.");
        Path ks = key(installed);
        System.out.println("The original signing certificate matches. Preparing the APK locally.");
        Path signed=tmp.resolve("signed.apk");
        run("Local signing failed. Keep your old app and its original key.",JAVA.toString(),"-jar",signer.toString(),"sign","--ks",ks.toString(),
                "--ks-key-alias","androiddebugkey","--ks-pass","pass:android","--key-pass","pass:android","--v4-signing-enabled","false","--out",signed.toString(),copy.toString());
        require(certificate(signed).equals(installed),"Final signature mismatch.");
        inspect(signed,true);
        Files.move(signed,output);
        System.out.println("PASS   "+output.getFileName()+" is signed and verified on this laptop.");
        if (from==279) System.out.println("Keep this file in reserve. Your original app is still installed.");
        System.out.println("Nothing was installed. Read RECOVERY-README.txt and verify the data before any recovery.");
    }
    public static void main(String[] args) {
        int status = 0;
        try {
            Path tmp=Files.createTempDirectory("Fynlo-verify-");
            try { prepare(tmp); }
            finally {
                try (Stream<Path> files = Files.list(tmp)) {
                    for (Path f : files.toList()) Files.deleteIfExists(f);
                }
                Files.delete(tmp);
            }
        } catch (Exception e) {
            System.err.println("STOP   "+e.getMessage());
            System.err.println("Your phone installation was not changed.");
            status = 1;
        }
        System.exit(status);
    }
}
