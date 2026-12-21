// A consumer without the kotlinx-serialization BOM must still get ONE aligned kotlinx-serialization version.
def file = new File(basedir, "target/dependencies.txt")
assert file.isFile() : "dependency list not found: ${file}"

def artifacts = ["kotlinx-serialization-core-jvm", "kotlinx-serialization-json-jvm", "kotlinx-serialization-json-io-jvm"]
def versions = [:]
file.eachLine { line ->
    // format: group:artifact:type:version:scope
    def parts = line.trim().split(":")
    if (parts.length >= 5 && parts[0] == "org.jetbrains.kotlinx" && parts[1] in artifacts) {
        versions[parts[1]] = parts[3]
    }
}

artifacts.each { assert versions.containsKey(it) : "${it} missing from consumer dependencies: ${versions}" }
assert versions.values().toSet().size() == 1 :
    "Misaligned kotlinx-serialization versions for a consumer without BOM (causes NoClassDefFoundError at runtime): ${versions}"
return true
