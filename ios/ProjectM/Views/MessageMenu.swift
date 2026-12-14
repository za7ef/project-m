// Copyright © 2026 za7ef
// 2.8.1 long-press menu in the iMessage/WhatsApp style: dimmed blurred background, a compact glass reaction capsule
// (one row: 6 emoji + «+»), the lifted message (scaled to fit, corners kept), and a separate glass actions list.
import SwiftUI

struct MessageMenuOverlay<Preview: View, Actions: View>: View {
    let frame: CGRect
    let outgoing: Bool
    let current: String?
    let showReactions: Bool
    let onReact: (String) -> Void
    let close: () -> Void
    @ViewBuilder let preview: () -> Preview
    @ViewBuilder let actions: () -> Actions

    static var more: [String] { ["😍", "🔥", "👏", "🙏", "😢", "😮", "😡", "🎉", "💯", "🤝", "😅", "🤔", "😎", "🥲", "💔", "✅", "👀", "🌹", "☕️", "🤲", "😴", "🙌", "💪", "⭐️"] }

    @State private var shown = false
    @State private var expanded = false
    @State private var actionsHeight: CGFloat = 260
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        GeometryReader { geo in
            let screen = geo.size
            let insets = ScreenInsets.current
            let maxH = max(120, screen.height * 0.42)
            let scale = frame.height > maxH ? maxH / frame.height : 1
            let bw = frame.width * scale, bh = frame.height * scale
            let capsuleH: CGFloat = showReactions ? 56 : 0
            let lower = expanded ? 230 : actionsHeight
            let total = capsuleH + bh + 10 + lower
            let desiredTop = frame.minY - capsuleH
            let top = min(max(insets.top + 8, desiredTop), max(insets.top + 8, screen.height - insets.bottom - 8 - total))

            ZStack(alignment: .topLeading) {
                Rectangle().fill(.ultraThinMaterial)
                    .overlay(Color.black.opacity(0.28))
                    .opacity(shown ? 1 : 0)
                    .ignoresSafeArea()
                    .onTapGesture { dismiss() }

                VStack(alignment: outgoing ? .leading : .trailing, spacing: 0) {
                    if showReactions {
                        reactionCapsule.padding(.bottom, 8)
                            .scaleEffect(shown ? 1 : 0.6, anchor: outgoing ? .bottomLeading : .bottomTrailing)
                            .opacity(shown ? 1 : 0)
                    }
                    preview()
                        .frame(width: frame.width, height: frame.height)
                        .scaleEffect(scale, anchor: .topLeading)
                        .frame(width: bw, height: bh, alignment: .topLeading)
                        .allowsHitTesting(false)
                        .shadow(color: .black.opacity(shown ? 0.3 : 0), radius: 12, y: 4)
                        .padding(.bottom, 10)
                    Group {
                        if expanded { moreGrid } else { actionsList }
                    }
                    .scaleEffect(shown ? 1 : 0.6, anchor: outgoing ? .topLeading : .topTrailing)
                    .opacity(shown ? 1 : 0)
                }
                .padding(.leading, outgoing ? min(max(12, frame.minX), max(12, screen.width - 12 - max(bw, 250))) : 0)
                .padding(.trailing, outgoing ? 0 : min(max(12, screen.width - frame.maxX), max(12, screen.width - 12 - max(bw, 250))))
                .frame(width: screen.width, alignment: outgoing ? .leading : .trailing)
                .offset(y: top)
            }
            .environment(\.layoutDirection, .leftToRight)
        }
        .ignoresSafeArea()
        .onAppear {
            withAnimation(reduceMotion ? .easeOut(duration: 0.15) : .spring(duration: 0.3, bounce: 0.2)) { shown = true }
        }
    }

    var reactionCapsule: some View {
        HStack(spacing: 4) {
            ForEach(ChatView.reactions, id: \.self) { e in
                Button { onReact(e); dismiss() } label: {
                    Text(e).font(.system(size: 26))
                        .frame(width: 38, height: 38)
                        .background(Circle().fill(current == e ? Color.white.opacity(0.25) : .clear))
                }
                .buttonStyle(.plain)
            }
            Button { withAnimation(.snappy) { expanded.toggle() } } label: {
                Image(systemName: expanded ? "xmark" : "plus").font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .frame(width: 38, height: 38)
                    .background(Circle().fill(.quaternary))
            }
            .buttonStyle(.plain)
            .accessibilityLabel("تفاعلات أخرى")
        }
        .padding(.horizontal, 7).padding(.vertical, 5)
        .glassEffect(.regular, in: .capsule)
        .fixedSize()
    }

    var moreGrid: some View {
        LazyVGrid(columns: Array(repeating: GridItem(.fixed(40), spacing: 4), count: 6), spacing: 6) {
            ForEach(Self.more, id: \.self) { e in
                Button { onReact(e); dismiss() } label: { Text(e).font(.system(size: 26)).frame(width: 40, height: 40) }
                    .buttonStyle(.plain)
            }
        }
        .padding(10)
        .glassEffect(.regular, in: .rect(cornerRadius: 22))
        .fixedSize()
    }

    var actionsList: some View {
        VStack(spacing: 0) {
            actions()
        }
        .buttonStyle(MenuRowStyle())
        .labelStyle(MenuRowLabel())
        // every action also closes the menu (slight delay so a share sheet can present first)
        .simultaneousGesture(TapGesture().onEnded {
            Task { try? await Task.sleep(for: .milliseconds(120)); dismiss() }
        })
        .frame(width: 250)
        .glassEffect(.regular, in: .rect(cornerRadius: 20))
        .environment(\.layoutDirection, L10n.direction)
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { actionsHeight = $0 }
    }

    func dismiss() {
        withAnimation(.easeIn(duration: 0.15)) { shown = false }
        Task { try? await Task.sleep(for: .milliseconds(150)); close() }
    }
}

struct MenuRowStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(configuration.role == .destructive ? Color.red : Color.primary)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .padding(.horizontal, 16)
            .background(configuration.isPressed ? Color.primary.opacity(0.1) : .clear)
            .contentShape(.rect)
    }
}

struct MenuRowLabel: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack {
            configuration.title.font(.system(size: 16))
            Spacer(minLength: 8)
            configuration.icon.font(.system(size: 16)).frame(width: 22)
        }
    }
}
