package io.microconfig.core.properties.templates

import com.samskivert.mustache.MustacheException
import io.microconfig.core.Microconfig
import io.microconfig.core.configtypes.ConfigTypeFilters.configType
import io.microconfig.core.configtypes.StandardConfigType.APPLICATION
import io.microconfig.core.properties.ConfigFormat
import io.microconfig.core.properties.ConfigFormat.PROPERTIES
import io.microconfig.core.properties.ConfigFormat.YAML
import io.microconfig.core.properties.templates.impl.MustacheTemplateProcessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

class MustacheTemplateProcessorTest {
    @TempDir
    lateinit var root: Path

    @BeforeEach
    fun createEnvironment() {
        Files.createDirectories(root.resolve("envs"))
        Files.writeString(root.resolve("envs/dev.yaml"), "{}\n")
    }

    @Test
    fun renderYamlPathReferencedByPropertiesAsPlainText() {
        writeComponent("source", YAML, "path: C:\\temp\\new\n")
        writeComponent("target", PROPERTIES, "path=\${source@path}\n")
        assertEquals("C:\\temp\\new", render("target", "{{{path}}}"))
    }

    private fun writeComponent(component: String, format: ConfigFormat, content: String) {
        val file = root.resolve("components/$component/application${format.extension()}")
        Files.createDirectories(file.parent)
        Files.writeString(file, content)
    }

    private fun render(component: String, template: String): String {
        val microconfig = Microconfig.searchConfigsIn(root.toFile())
        val properties =
            microconfig
                .environments()
                .getOrCreateByName("dev")
                .findComponentWithName(component)
                .getPropertiesFor(configType(APPLICATION))
                .resolveBy(microconfig.resolver())
                .first()
        return MustacheTemplateProcessor()
            .process("mustache", File("template.mustache"), template, properties)
    }

    @Test
    fun decodePropertiesEscapesBeforeRendering() {
        writeComponent(
            "target",
            PROPERTIES,
            "path=C:\\\\temp\\\\new\nline=first\\nsecond\ncolor=\\#ff0000\nquoted=\\\"quoted\\\"\nunicode=\\u0041\n",
        )
        assertEquals(
            "C:\\temp\\new|first\nsecond|#ff0000|\"quoted\"|A",
            render("target", "{{{path}}}|{{{line}}}|{{{color}}}|{{{quoted}}}|{{unicode}}"),
        )
    }

    @Test
    fun preserveLiteralYamlBlockContents() {
        writeComponent("target", YAML, "code: |-\n  \"left\" + \"right\"\n")
        assertEquals("\"left\" + \"right\"", render("target", "{{{code}}}"))
    }

    @Test
    fun keepTemporaryPropertiesAvailableToTemplates() {
        writeComponent("target", PROPERTIES, "#var path=C:\\\\temp\\\\new\n")
        assertEquals("C:\\temp\\new", render("target", "{{{path}}}"))
    }

    @Test
    fun renderYamlTemporaryPropertiesAsPlainText() {
        writeComponent("target", YAML, "#var color: #ff0000\n")
        assertEquals("#ff0000", render("target", "{{{color}}}"))
    }

    @Test
    fun splitNestedPropertyIntoTrimmedItems() {
        writeComponent("target", YAML, "cluster:\n  hosts: server1:8080,  server2:8081\n")
        assertEquals(
            "[server1:8080][server2:8081]",
            render("target", "{{#cluster}}{{#hosts|>name}}[{{name}}]{{/hosts|>name}}{{/cluster}}"),
        )
    }

    @Test
    fun renderNumericAndQuotedSourcesAsSingleItems() {
        writeComponent("target", YAML, "port: 9090\nquotedPort: \"9090\"\n")
        assertEquals(
            "[9090]/[9090]",
            render("target", "{{#port|>value}}[{{value}}]{{/port|>value}}/" +
                "{{#quotedPort|>value}}[{{value}}]{{/quotedPort|>value}}"),
        )
    }

    @Test
    fun exposePairFieldsUnderNamesFromTheSection() {
        writeComponent("target", YAML, "hosts: 'server1:8080, server2 : 8081'\n")
        assertEquals(
            "server1=8080;server2=8081;",
            render("target", "{{#hosts|>a:b}}{{a}}={{b}};{{/hosts|>a:b}}"),
        )
    }

    @Test
    fun stopAtTheTrailingDelimiterWhenSpecified() {
        writeComponent("target", YAML, "hosts: 'server1:8080:tcp, server2:8081:'\n")
        assertEquals(
            "[server1:8080][server2:8081]|[server1:8080:tcp][server2:8081:]",
            render(
                "target",
                "{{#hosts|>host:port:}}[{{host}}:{{port}}]{{/hosts|>host:port:}}|" +
                    "{{#hosts|>host:port}}[{{host}}:{{port}}]{{/hosts|>host:port}}",
            ),
        )
    }

    @Test
    fun exposeFieldsSeparatedByDifferentDelimiters() {
        writeComponent("target", YAML, "hosts: server-blue:8080, server-green:8081\n")
        assertEquals(
            "server/blue/8080;server/green/8081;",
            render("target", "{{#hosts|>name-name2:name3}}{{name}}/{{name2}}/{{name3}};{{/hosts|>name-name2:name3}}"),
        )
    }

    @Test
    fun findNestedSourceWithDotInFieldPattern() {
        writeComponent("target", YAML, "cluster:\n  hosts: server.blue::8080, server.green::8081\n")
        assertEquals(
            "server/blue/8080;server/green/8081;",
            render("target", "{{#cluster}}{{#hosts|>a.b::c}}{{a}}/{{b}}/{{c}};{{/hosts|>a.b::c}}{{/cluster}}"),
        )
    }

    @Test
    fun preferLiteralKeysAndSkipEmptyOrMissingLists() {
        writeComponent(
            "target", YAML,
            "hosts: server1, server2\n'hosts|split': literal\n" +
                "cluster:\n  hosts: server3, server4\n  'hosts|split': nested\nempty: '  '\n",
        )
        assertEquals(
            "literal/nested",
            render(
                "target",
                "{{hosts|split}}/{{cluster.hosts|split}}" +
                    "{{#empty|>name}}empty{{/empty|>name}}{{#missing|>a:b}}missing{{/missing|>a:b}}" +
                    "{{#entrySet|>name}}synthetic{{/entrySet|>name}}",
            ),
        )
    }

    @Test
    fun resolveParentLiteralKeysAlongsideLocalTransformations() {
        writeComponent(
            "target", YAML,
            """
            'hosts|split': legacy
            'hosts|a:b': null
            child:
              hosts: server1, server2
            """.trimIndent(),
        )
        assertEquals(
            "legacy/empty/[server1][server2]",
            render(
                "target",
                "{{#child}}{{hosts|split}}/{{^hosts|a:b}}empty{{/hosts|a:b}}/" +
                    "{{#hosts|>name}}[{{name}}]{{/hosts|>name}}{{/child}}",
            ),
        )
    }

    @Test
    fun preferExistingDottedLookupOverTransformation() {
        writeComponent(
            "target", YAML,
            "cluster:\n  'hosts|a': {b: legacy}\n  hosts: server.blue\n",
        )
        assertEquals("legacy", render("target", "{{cluster.hosts|a.b}}"))
    }

    @Test
    fun resolveIndexedSourceWithDotInFieldPattern() {
        writeComponent("target", YAML, "clusters: [{hosts: 'server.blue:8080'}]\n")
        assertEquals(
            "server/blue/8080|server.blue:8080",
            render(
                "target",
                "{{#clusters.0}}{{#hosts|>a.b:c}}{{a}}/{{b}}/{{c}}{{/hosts|>a.b:c}}|" +
                    "{{hosts|>name.0.name}}{{/clusters.0}}",
            ),
        )
    }

    @Test
    fun respectShadowedSourceWithDotInFieldPattern() {
        writeComponent(
            "target", YAML,
            "hosts: outer.blue:8080\nchild: {hosts: null}\n",
        )
        val section = "hosts|>a.b:c"
        assertEquals(
            "empty",
            render("target", "{{#child}}{{#$section}}unexpected{{/$section}}{{^$section}}empty{{/$section}}{{/child}}"),
        )
    }

    @Test
    fun splitDeclaredSourceWithSpecialMustacheName() {
        writeComponent("target", YAML, "this: one,two\n")
        assertEquals("[one][two]", render("target", "{{#this|>name}}[{{name}}]{{/this|>name}}"))
    }

    @Test
    fun reportMalformedPair() {
        writeComponent("target", YAML, "hosts: server1:8080, server2\n")
        val error = assertThrows(MustacheException.Context::class.java) {
            render("target", "{{#hosts|>host:port}}{{host}}:{{port}}{{/hosts|>host:port}}")
        }
        assertEquals("Expected ':' after field 'host'", error.cause?.message)
    }

    @Test
    fun reportMissingTrailingDelimiter() {
        writeComponent("target", YAML, "hosts: server1:8080\n")
        val error = assertThrows(MustacheException.Context::class.java) {
            render("target", "{{#hosts|>host:port:}}{{port}}{{/hosts|>host:port:}}")
        }
        assertEquals("Expected ':' after field 'port'", error.cause?.message)
    }
}
