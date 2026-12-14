// Copyright © 2026 za7ef
// 2.10.4: the link preview card in a bubble (WhatsApp style) and the card above the composer.

import SwiftUI
import UIKit

private func durationText(_ s: Int) -> String {
    s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
}

/// In the bubble: wide image on top (▶ + length for videos) or a small square for icons; bold title, 2 lines, domain.
struct LinkPreviewCard: View {
    let preview: LinkPreview
    let color: Color
    var flush = false   // 2.10.6: inside the bubble edge to edge (no inset, no rounded card)
    @Environment(\.openURL) private var openURL

    var body: some View {
        let img = preview.image.flatMap(UIImage.init(data:))
        let wide = img.map { preview.video == true || ($0.size.width >= 200 && $0.size.width / max(1, $0.size.height) >= 1.3) } ?? false
        Button {
            if let u = URL(string: preview.url) { openURL(u) }
        } label: {
            VStack(alignment: .leading, spacing: 0) {
                if wide, let img {
                    Image(uiImage: img).resizable().aspectRatio(contentMode: .fill)
                        .frame(minWidth: 250, maxWidth: flush ? .infinity : 250)   // 2.10.7: flush = the whole bubble width
                        .frame(height: 250 / min(2, max(1.3, img.size.width / max(1, img.size.height))))
                        .clipped()
                        .overlay {
                            if preview.video == true {
                                Image(systemName: "play.fill").font(.system(size: 20)).foregroundStyle(.white)
                                    .frame(width: 46, height: 46).background(.black.opacity(0.55), in: Circle())
                            }
                        }
                        .overlay(alignment: .bottomTrailing) {
                            if preview.video == true, let d = preview.duration {
                                Text(durationText(d)).font(Theme.plex("SemiBold", 11)).foregroundStyle(.white)
                                    .padding(.horizontal, 5).padding(.vertical, 1)
                                    .background(.black.opacity(0.7), in: RoundedRectangle(cornerRadius: 4)).padding(6)
                            }
                        }
                        .environment(\.layoutDirection, .leftToRight)
                }
                HStack(alignment: .center, spacing: 8) {
                    if !wide, let img {
                        Image(uiImage: img).resizable().aspectRatio(contentMode: .fill)
                            .frame(width: 56, height: 56).clipShape(RoundedRectangle(cornerRadius: 6))
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        if !preview.title.isEmpty {
                            Text(preview.title).font(Theme.plex("Bold", 14)).lineLimit(2)
                        }
                        if let d = preview.desc, !d.isEmpty {
                            Text(d).font(Theme.plex("Regular", 12)).opacity(0.8).lineLimit(2)
                        }
                        Text(siteLine).font(Theme.plex("Regular", 11)).opacity(0.6).lineLimit(1)
                    }
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(8)
            }
            // 2.10.7: flush cards stretch to the bubble's full width (a fixed 250 left an empty strip on one side)
            .frame(minWidth: 250, maxWidth: flush ? .infinity : 250)
            .foregroundStyle(color)
            .background(color.opacity(flush ? 0.1 : 0.08))
            .clipShape(RoundedRectangle(cornerRadius: flush ? 0 : 10))
        }
        .buttonStyle(.plain)
    }

    var siteLine: String {
        guard let s = preview.site, !s.isEmpty else { return preview.domain }
        return s == preview.domain ? s : s + " · " + preview.domain
    }
}

/// Above the composer while typing; × drops it for this URL.
struct ComposerLinkPreview: View {
    let preview: LinkPreview
    let onRemove: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            if let img = preview.image.flatMap(UIImage.init(data:)) {
                Image(uiImage: img).resizable().aspectRatio(contentMode: .fill)
                    .frame(width: 48, height: 48).clipShape(RoundedRectangle(cornerRadius: 8))
                    .overlay { if preview.video == true { Image(systemName: "play.fill").font(.system(size: 14)).foregroundStyle(.white).shadow(radius: 2) } }
            }
            VStack(alignment: .leading, spacing: 1) {
                Text(preview.title.isEmpty ? preview.domain : preview.title).font(Theme.plex("SemiBold", 14)).lineLimit(1)
                if let d = preview.desc, !d.isEmpty { Text(d).font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).lineLimit(1) }
                Text(preview.domain).font(Theme.plex("Regular", 11)).foregroundStyle(.secondary).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button(action: onRemove) {
                Image(systemName: "xmark").font(.system(size: 13, weight: .semibold)).foregroundStyle(.secondary)
                    .frame(width: 30, height: 30).contentShape(Circle())
            }
            .accessibilityLabel(Text("إزالة المعاينة"))
        }
        .padding(8)
        .glassEffect(.regular, in: RoundedRectangle(cornerRadius: 14))
    }
}
