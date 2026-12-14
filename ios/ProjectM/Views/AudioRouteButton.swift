// Copyright © 2026 za7ef
// 2.10.2: the call screens' speaker button. Nothing connected: a loudspeaker toggle (as before). A headset or car
// audio connected: a menu of outputs with their icons and a check on the current one; the icon shows the route.
import SwiftUI

struct AudioRouteButton: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    /// 72 pt with a caption (voice call) or 52 pt (video call bar)
    var large = true

    private var routes: CallRoutes { CallRoutes.shared }
    private var on: Bool { routes.hasExternal ? false : call.speaker }
    private var icon: String { routes.hasExternal ? routes.buttonIcon : "speaker.wave.3.fill" }
    private var title: String { routes.hasExternal ? String(localized: "الصوت") : String(localized: "مكبر الصوت") }

    var body: some View {
        if large {
            VStack(spacing: 8) {
                control
                Text(title).font(Theme.plex("Regular", 13)).foregroundStyle(.white.opacity(0.9))
            }
        } else {
            control
        }
    }

    private var face: some View {
        Image(systemName: icon)
            .font(.system(size: large ? 26 : 20, weight: .semibold))
            .foregroundStyle(on ? Color.black : Color.white)
            .frame(width: large ? 72 : 52, height: large ? 72 : 52)
            .contentShape(.circle)
    }

    @ViewBuilder private var control: some View {
        Group {
            if routes.hasExternal {
                Menu {
                    // a Picker inside a Menu shows each output's icon, with a check on the current one
                    Picker(String(localized: "الصوت"), selection: Binding(
                        get: { routes.currentId },
                        set: { id in if let r = routes.routes.first(where: { $0.id == id }) { model.selectRoute(r) } })) {
                        ForEach(routes.routes) { r in Label(r.name, systemImage: r.icon).tag(r.id) }
                    }
                    .pickerStyle(.inline)
                } label: { face }
            } else {
                Button { model.toggleSpeaker() } label: { face }
            }
        }
        .buttonStyle(.plain)
        .glassEffect(on ? Glass.regular.tint(.white).interactive() : Glass.regular.interactive(), in: .circle)
        .accessibilityLabel(title)
        .onAppear { routes.refresh() }
    }
}
