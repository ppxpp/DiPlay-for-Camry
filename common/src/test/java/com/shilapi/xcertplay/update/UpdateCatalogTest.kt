package com.shilapi.xcertplay.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class UpdateCatalogTest {
    private fun manifest(
        versionCode: Long = 100L,
        schemaVersion: Int = 1,
        artifacts: String = """
            [
              {
                "name": "DiPlay-0.3.0.apk",
                "arch": "universal",
                "url": "https://dl.example.com/DiPlay-0.3.0.apk",
                "checksumsUrl": "https://dl.example.com/SHA256SUMS.txt"
              }
            ]
        """.trimIndent(),
    ) = """
        {
          "schemaVersion": $schemaVersion,
          "version": "0.3.0",
          "versionCode": $versionCode,
          "mandatory": false,
          "artifacts": $artifacts
        }
    """.trimIndent()

    @Test
    fun parsesTheLatestManifest() {
        val release = UpdateCatalog.parse(manifest())

        assertEquals("0.3.0", release?.tagName)
        assertEquals(100L, release?.versionCode)
        assertEquals("DiPlay-0.3.0.apk", release?.apkName)
        assertEquals("https://dl.example.com/DiPlay-0.3.0.apk", release?.apkUrl)
        assertEquals("https://dl.example.com/SHA256SUMS.txt", release?.checksumsUrl)
    }

    @Test
    fun parsesReleaseNotes() {
        val json = """
            {
              "schemaVersion": 1,
              "version": "0.3.0",
              "versionCode": 100,
              "releaseNotes": "Fixed the reconnect race\nFaster hotspot reuse",
              "artifacts": [
                {
                  "name": "DiPlay-0.3.0.apk",
                  "arch": "universal",
                  "url": "https://dl.example.com/DiPlay-0.3.0.apk",
                  "checksumsUrl": "https://dl.example.com/SHA256SUMS.txt"
                }
              ]
            }
        """.trimIndent()

        val release = UpdateCatalog.parse(json)

        assertEquals("Fixed the reconnect race\nFaster hotspot reuse", release?.releaseNotes)
    }

    @Test
    fun capsOversizedReleaseNotes() {
        val notes = "x".repeat(UpdateCatalog.MAX_RELEASE_NOTES_CHARS + 10)
        val json = manifest().replace(
            "\"mandatory\": false,",
            "\"releaseNotes\": \"$notes\",",
        )

        val release = UpdateCatalog.parse(json)

        assertEquals(UpdateCatalog.MAX_RELEASE_NOTES_CHARS, release?.releaseNotes?.length)
    }

    @Test
    fun prefersTheUniversalApkWhenSeveralArtifactsExist() {
        val artifacts = """
            [
              {
                "name": "DiPlay-arm64.apk",
                "arch": "arm64-v8a",
                "url": "https://dl.example.com/DiPlay-arm64.apk",
                "checksumsUrl": "https://dl.example.com/SHA256SUMS.txt"
              },
              {
                "name": "DiPlay-universal.apk",
                "arch": "universal",
                "url": "https://dl.example.com/DiPlay-universal.apk",
                "checksumsUrl": "https://dl.example.com/SHA256SUMS.txt"
              }
            ]
        """.trimIndent()

        val release = UpdateCatalog.parse(manifest(artifacts = artifacts))

        assertEquals("DiPlay-universal.apk", release?.apkName)
        assertEquals("https://dl.example.com/DiPlay-universal.apk", release?.apkUrl)
    }

    @Test
    fun requiresAValidVersionCode() {
        assertNull(UpdateCatalog.parse(manifest(versionCode = 0L)))
    }

    @Test
    fun returnsNullWithoutAnApkArtifact() {
        val artifacts = """
            [
              {
                "name": "notes.txt",
                "arch": "universal",
                "url": "https://dl.example.com/notes.txt",
                "checksumsUrl": "https://dl.example.com/SHA256SUMS.txt"
              }
            ]
        """.trimIndent()

        assertNull(UpdateCatalog.parse(manifest(artifacts = artifacts)))
    }

    @Test
    fun returnsNullWithoutChecksums() {
        val artifacts = """
            [
              {
                "name": "DiPlay-0.3.0.apk",
                "arch": "universal",
                "url": "https://dl.example.com/DiPlay-0.3.0.apk"
              }
            ]
        """.trimIndent()

        assertNull(UpdateCatalog.parse(manifest(artifacts = artifacts)))
    }

    @Test
    fun rejectsAnUnknownSchemaAndInsecureUrls() {
        assertNull(UpdateCatalog.parse(manifest(schemaVersion = 2)))
        val insecure = """
            [
              {
                "name": "DiPlay-0.3.0.apk",
                "arch": "universal",
                "url": "http://dl.example.com/DiPlay-0.3.0.apk",
                "checksumsUrl": "http://dl.example.com/SHA256SUMS.txt"
              }
            ]
        """.trimIndent()
        assertNull(UpdateCatalog.parse(manifest(artifacts = insecure)))
    }
    private fun releaseWith(apkName: String = "DiPlay-0.2.22.apk", apkUrl: String, checksumsUrl: String = GITHUB + "SHA256SUMS.txt") = """
        [{"tag_name": "v0.2.22", "draft": false, "assets": [
          {"name": ${org.json.JSONObject.quote(apkName)}, "browser_download_url": ${org.json.JSONObject.quote(apkUrl)}},
          {"name": "SHA256SUMS.txt", "browser_download_url": ${org.json.JSONObject.quote(checksumsUrl)}}
        ]}]
    """.trimIndent()

    @org.junit.Ignore("Camry fork uses the local update manifest, not GitHub release assets")
    @Test
    fun acceptsTheAssetsOfARealRelease() {
        val release = UpdateCatalog.parse(releaseWith(apkUrl = GITHUB + "DiPlay-0.2.22.apk"))
        assertEquals("DiPlay-0.2.22.apk", release?.apkName)
    }

    @Test
    fun refusesAnApkNameThatLeavesTheDownloadFolder() {
        for (name in listOf("../../evil.apk", "..\\evil.apk", "/data/evil.apk", "sub/evil.apk", ".apk", "evil.apk\u0000.txt.apk")) {
            assertNull(name, UpdateCatalog.parse(releaseWith(apkName = name, apkUrl = GITHUB + "x.apk")))
        }
    }

    @Test
    fun refusesDownloadUrlsThatAreNotHttpsOnGithub() {
        for (url in listOf(
            "http://github.com/shihabal3amri/DiPlay/releases/download/v0.2.22/DiPlay-0.2.22.apk",
            "https://evil.example/DiPlay-0.2.22.apk",
            "https://github.com.evil.example/DiPlay-0.2.22.apk",
            "https://github.com@evil.example/DiPlay-0.2.22.apk",
            "https://evil.example/github.com/DiPlay-0.2.22.apk",
            "file:///sdcard/DiPlay-0.2.22.apk",
            "ftp://github.com/DiPlay-0.2.22.apk",
        )) {
            assertNull(url, UpdateCatalog.parse(releaseWith(apkUrl = url)))
            assertNull(url, UpdateCatalog.parse(releaseWith(apkUrl = GITHUB + "x.apk", checksumsUrl = url)))
        }
    }

    private companion object {
        const val GITHUB = "https://github.com/shihabal3amri/DiPlay/releases/download/v0.2.22/"
    }
}
