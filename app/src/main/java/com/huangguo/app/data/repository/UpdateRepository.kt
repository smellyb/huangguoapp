package com.huangguo.app.data.repository

import com.huangguo.app.core.network.ApiClient
import com.huangguo.app.core.network.ApiException
import com.huangguo.app.data.model.GitHubReleaseDto
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.VersionCheckResult

class UpdateRepository(
    private val apiClient: ApiClient
) {
    suspend fun checkLatestVersion(
        currentVersion: String,
        forceRefresh: Boolean = false,
        repo: String = OfficialCatalogDefaults.GITHUB_REPO
    ): VersionCheckResult {
        val releaseApiUrl = "https://api.github.com/repos/$repo/releases/latest"
        val rawGradleUrl = "https://raw.githubusercontent.com/$repo/main/app/build.gradle"
        val fallbackUrl = "https://github.com/$repo/releases"

        return try {
            val release = apiClient.getJson(
                url = releaseApiUrl,
                serializer = GitHubReleaseDto.serializer(),
                ttlMs = VERSION_TTL_MS,
                forceRefresh = forceRefresh,
                headers = mapOf("Accept" to "application/vnd.github+json")
            )
            val latest = release.tagName.orEmpty().removePrefix("v").removePrefix("V").trim()
            if (latest.isNotEmpty()) {
                val apkUrl = release.assets.firstOrNull {
                    it.name?.endsWith(".apk", ignoreCase = true) == true
                }?.browserDownloadUrl
                VersionCheckResult(
                    ok = true,
                    currentVersion = currentVersion,
                    latestVersion = latest,
                    hasUpdate = compareSemver(latest, currentVersion) > 0,
                    releaseName = release.name?.takeIf { it.isNotBlank() } ?: "v$latest",
                    releaseNotes = release.body,
                    releaseUrl = release.htmlUrl ?: fallbackUrl,
                    downloadUrl = apkUrl ?: release.htmlUrl ?: fallbackUrl,
                    publishedAt = release.publishedAt
                )
            } else {
                VersionCheckResult(ok = false, currentVersion = currentVersion, error = "未获取到有效发布版本")
            }
        } catch (err: ApiException) {
            if (err.status == 403 || err.status == 404) {
                return try {
                    val gradleText = apiClient.getText(
                        url = rawGradleUrl,
                        ttlMs = VERSION_TTL_MS,
                        forceRefresh = forceRefresh
                    )
                    val latest = extractVersionNameFromGradle(gradleText).orEmpty()
                    if (latest.isNotEmpty()) {
                        VersionCheckResult(
                            ok = true,
                            currentVersion = currentVersion,
                            latestVersion = latest,
                            hasUpdate = compareSemver(latest, currentVersion) > 0,
                            releaseName = "v$latest",
                            releaseUrl = fallbackUrl
                        )
                    } else {
                        VersionCheckResult(ok = false, currentVersion = currentVersion, error = "版本号无效")
                    }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (rawErr: Exception) {
                    VersionCheckResult(
                        ok = false,
                        currentVersion = currentVersion,
                        error = rawErr.message ?: "检查更新失败"
                    )
                }
            }
            VersionCheckResult(
                ok = false,
                currentVersion = currentVersion,
                error = err.message
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            VersionCheckResult(
                ok = false,
                currentVersion = currentVersion,
                error = e.message ?: "无法连接更新服务"
            )
        }
    }

    companion object {
        private const val VERSION_TTL_MS = 10 * 60 * 1000L
        private val VERSION_NAME_REGEX = Regex("""versionName\s*=?\s*["']([^"']+)["']""")

        fun extractVersionNameFromGradle(gradleText: String): String? {
            return VERSION_NAME_REGEX.find(gradleText)
                ?.groupValues
                ?.getOrNull(1)
                ?.removePrefix("v")
                ?.removePrefix("V")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }

        fun compareSemver(a: String, b: String): Int {
            val normA = a.trim().removePrefix("v").removePrefix("V").substringBefore("+")
            val normB = b.trim().removePrefix("v").removePrefix("V").substringBefore("+")
            val coreA = normA.substringBefore("-")
            val coreB = normB.substringBefore("-")
            val preA = normA.substringAfter("-", "")
            val preB = normB.substringAfter("-", "")

            val pa = coreA.split(".").map { it.toIntOrNull() ?: 0 }
            val pb = coreB.split(".").map { it.toIntOrNull() ?: 0 }
            val len = maxOf(pa.size, pb.size)
            for (i in 0 until len) {
                val na = pa.getOrElse(i) { 0 }
                val nb = pb.getOrElse(i) { 0 }
                if (na != nb) return na.compareTo(nb)
            }
            // SemVer 2.0: a release version has higher precedence than a pre-release version
            return when {
                preA.isEmpty() && preB.isEmpty() -> 0
                preA.isEmpty() -> 1
                preB.isEmpty() -> -1
                else -> comparePrerelease(preA, preB)
            }
        }

        private fun comparePrerelease(preA: String, preB: String): Int {
            val partsA = preA.split(".")
            val partsB = preB.split(".")
            val len = minOf(partsA.size, partsB.size)
            for (i in 0 until len) {
                val segA = partsA[i]
                val segB = partsB[i]
                if (segA == segB) continue
                val numA = segA.toIntOrNull()
                val numB = segB.toIntOrNull()
                return when {
                    numA != null && numB != null -> numA.compareTo(numB)
                    numA != null -> -1 // Numeric identifiers always have lower precedence than non-numeric
                    numB != null -> 1
                    else -> segA.compareTo(segB)
                }
            }
            return partsA.size.compareTo(partsB.size)
        }
    }
}
