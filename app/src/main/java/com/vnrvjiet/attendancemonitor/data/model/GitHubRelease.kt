package com.vnrvjiet.attendancemonitor.data.model

import com.google.gson.annotations.SerializedName

data class GitHubRelease(
    @SerializedName("tag_name")
    val tagName: String?,
    @SerializedName("name")
    val name: String?,
    @SerializedName("body")
    val body: String?,
    @SerializedName("assets")
    val assets: List<GitHubAsset>?
)

data class GitHubAsset(
    @SerializedName("name")
    val name: String?,
    @SerializedName("browser_download_url")
    val downloadUrl: String?
)
