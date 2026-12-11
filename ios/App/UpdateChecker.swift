import Foundation
import UIKit

/// Checks GitHub Releases for a newer PocketRisu-App version.
@MainActor
enum UpdateChecker {
    struct Release: Equatable, Identifiable {
        var id: String { tag }
        let tag: String
        let version: String
        let htmlURL: URL
        let ipaURL: URL?
        let notes: String
    }

    enum CheckResult: Equatable {
        case updateAvailable(Release)
        case upToDate(String)
        case failed
    }

    private static let latestAPI = URL(string: "https://api.github.com/repos/I-need-to-lose-weight/PocketRisu-App/releases/latest")!
    private static let releasesPage = URL(string: "https://github.com/I-need-to-lose-weight/PocketRisu-App/releases/latest")!
    private static let resumeCooldown: TimeInterval = 30 * 60
    private static let lastCheckKey = "update_last_check_ts"
    private static let skippedTagKey = "update_skipped_tag"

    static var currentVersion: String {
        (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "1.0.0"
    }

    /// Automatic check on launch (`force: true`: always check) or foreground resume (30 min cooldown).
    static func checkAutomatically(force: Bool = true) async -> Release? {
        if !force {
            let now = Date().timeIntervalSince1970
            let last = UserDefaults.standard.double(forKey: lastCheckKey)
            guard now - last >= resumeCooldown else { return nil }
        }
        guard case .updateAvailable(let release) = await fetch() else { return nil }
        let skipped = UserDefaults.standard.string(forKey: skippedTagKey)
        if skipped == release.tag { return nil }
        return release
    }

    /// Manual check triggered from Settings (bypasses cooldown and skipped tag).
    static func checkManually() async -> CheckResult {
        await fetch()
    }

    static func skip(tag: String) {
        UserDefaults.standard.set(tag, forKey: skippedTagKey)
    }

    static func open(_ url: URL) {
        UIApplication.shared.open(url)
    }

    private static func fetch() async -> CheckResult {
        var req = URLRequest(url: latestAPI, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        req.setValue("PocketRisu-iOS/\(currentVersion)", forHTTPHeaderField: "User-Agent")
        do {
            let (data, response) = try await URLSession.shared.data(for: req)
            guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
                return .failed
            }
            UserDefaults.standard.set(Date().timeIntervalSince1970, forKey: lastCheckKey)
            let decoded = try JSONDecoder().decode(GitHubRelease.self, from: data)
            if decoded.draft == true || decoded.prerelease == true {
                return .upToDate(currentVersion)
            }
            let tag = decoded.tagName.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !tag.isEmpty else { return .failed }
            let version = normalize(tag)
            guard isNewer(remote: version, current: currentVersion) else {
                return .upToDate(currentVersion)
            }
            let htmlURL = decoded.htmlUrl.flatMap(URL.init(string:)).flatMap { isAllowedGitHubURL($0) ? $0 : nil } ?? releasesPage
            let ipaURL = decoded.assets?
                .first(where: { $0.name.lowercased().hasSuffix(".ipa") })
                .flatMap { URL(string: $0.browserDownloadUrl) }
                .flatMap { isAllowedGitHubURL($0) ? $0 : nil }
            let notes = (decoded.body ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            return .updateAvailable(Release(tag: tag, version: version, htmlURL: htmlURL, ipaURL: ipaURL, notes: notes))
        } catch {
            return .failed
        }
    }

    private static func isAllowedGitHubURL(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https",
              let host = url.host?.lowercased() else { return false }
        return host == "github.com"
            || host.hasSuffix(".github.com")
            || host == "githubusercontent.com"
            || host.hasSuffix(".githubusercontent.com")
    }

    private static func normalize(_ raw: String) -> String {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("v") || s.hasPrefix("V") { s.removeFirst() }
        if let dash = s.firstIndex(of: "-") { s = String(s[..<dash]) }
        if let plus = s.firstIndex(of: "+") { s = String(s[..<plus]) }
        return s
    }

    static func isNewer(remote: String, current: String) -> Bool {
        let r = normalize(remote).split(separator: ".").map { Int($0) ?? 0 }
        let c = normalize(current).split(separator: ".").map { Int($0) ?? 0 }
        let n = max(r.count, c.count)
        for i in 0..<n {
            let rv = i < r.count ? r[i] : 0
            let cv = i < c.count ? c[i] : 0
            if rv != cv { return rv > cv }
        }
        return false
    }

    private struct GitHubRelease: Decodable {
        struct Asset: Decodable {
            let name: String
            let browserDownloadUrl: String

            enum CodingKeys: String, CodingKey {
                case name
                case browserDownloadUrl = "browser_download_url"
            }
        }

        let tagName: String
        let htmlUrl: String?
        let body: String?
        let draft: Bool?
        let prerelease: Bool?
        let assets: [Asset]?

        enum CodingKeys: String, CodingKey {
            case tagName = "tag_name"
            case htmlUrl = "html_url"
            case body
            case draft
            case prerelease
            case assets
        }
    }
}
