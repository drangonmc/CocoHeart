package cn.hotcoco.cocoheart.verify;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipFile;

/**
 * 仅读取已编译文件，列出旧环境能找到、新环境找不到的调用。
 * 同名方法还要核对参数和返回值。没有发现差异也不能代替实际进服测试。
 */
public final class PluginReferences {
    private record Signature(String name, String descriptor) {}

    private record Member(String owner, Signature signature) {}

    private record Type(Set<Signature> members, Set<String> parents) {}

    public static void main(String[] args) throws IOException {
        if (args.length != 3) {
            throw new IllegalArgumentException("需要旧测试服目录、新测试服目录、旧插件目录");
        }
        var oldServer = readServer(Path.of(args[0]));
        var newServer = readServer(Path.of(args[1]));
        int differences = 0;
        var plugins = jars(Path.of(args[2]));
        if (plugins.isEmpty()) {
            throw new IllegalArgumentException("找不到待核对的插件");
        }
        for (var plugin : plugins) {
            var missing = new TreeSet<String>();
            for (var ref : callsFrom(plugin)) {
                if (contains(oldServer, ref) && !contains(newServer, ref)) {
                    missing.add(ref.owner + "." + ref.signature.name + " " + ref.signature.descriptor);
                }
            }
            System.out.println(plugin.getFileName() + "\t" + missing.size());
            missing.forEach(line -> System.out.println("  " + line));
            differences += missing.size();
        }
        if (differences > 0) {
            System.exit(2);
        }
    }

    private static boolean contains(Map<String, Type> server, Member ref) {
        Type type = server.get(ref.owner);
        if (type == null) {
            return false;
        }
        if (type.members.contains(ref.signature)) {
            return true;
        }
        // 构造方法不能继承，其他调用可能已挪到父类或接口。
        if (!ref.signature.name.equals("<init>")) {
            for (String parent : type.parents) {
                if (contains(server, new Member(parent, ref.signature))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<Member> callsFrom(Path plugin) throws IOException {
        Set<Member> calls = new HashSet<>();
        try (var zip = new ZipFile(plugin.toFile())) {
            for (var entry : zip.stream().toList()) {
                if (!entry.getName().endsWith(".class")) {
                    continue;
                }
                try (var input = zip.getInputStream(entry)) {
                    var model = ClassFile.of().parse(input.readAllBytes());
                    for (var constant : model.constantPool()) {
                        if (constant instanceof MemberRefEntry ref) {
                            var signature = new Signature(ref.name().stringValue(), ref.type().stringValue());
                            calls.add(new Member(ref.owner().asInternalName(), signature));
                        }
                    }
                }
            }
        }
        return calls;
    }

    private static Map<String, Type> readServer(Path folder) throws IOException {
        Map<String, Type> types = new HashMap<>();
        for (var subfolder : List.of("libraries", "versions")) {
            for (var path : jars(folder.resolve(subfolder))) {
                try (var zip = new ZipFile(path.toFile())) {
                    for (var entry : zip.stream().toList()) {
                        if (!isGameClass(entry.getName())) {
                            continue;
                        }
                        try (var input = zip.getInputStream(entry)) {
                            var model = ClassFile.of().parse(input.readAllBytes());
                            types.put(model.thisClass().asInternalName(), describe(model));
                        }
                    }
                }
            }
        }
        if (!types.containsKey("net/minecraft/core/BlockPos") || !types.containsKey("org/bukkit/World")) {
            throw new IOException("目录缺少游戏或插件接口文件 " + folder);
        }
        return types;
    }

    private static Type describe(ClassModel model) {
        Set<Signature> members = new HashSet<>();
        model.methods().forEach(m -> members.add(new Signature(m.methodName().stringValue(), m.methodType().stringValue())));
        model.fields().forEach(f -> members.add(new Signature(f.fieldName().stringValue(), f.fieldType().stringValue())));
        Set<String> parents = new HashSet<>();
        model.superclass().map(ClassEntry::asInternalName).ifPresent(parents::add);
        model.interfaces().forEach(i -> parents.add(i.asInternalName()));
        return new Type(members, parents);
    }

    private static boolean isGameClass(String name) {
        return name.endsWith(".class") && (name.startsWith("net/minecraft/")
                || name.startsWith("org/bukkit/") || name.startsWith("io/papermc/")
                || name.startsWith("fun/bm/lophine/") || name.startsWith("org/leavesmc/"));
    }

    private static List<Path> jars(Path folder) throws IOException {
        try (var files = Files.walk(folder)) {
            return files.filter(path -> path.toString().endsWith(".jar")).sorted().toList();
        }
    }
}
