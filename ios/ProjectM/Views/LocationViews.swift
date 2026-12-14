// Copyright © 2026 za7ef
// 2.7 location: a WhatsApp-style map sheet to pick what to send, and a full-screen map for a location bubble.
// Apple MapKit only. The map, the search and nearby places run on the phone; only the chosen point is sent, E2E encrypted.
import CoreLocation
import MapKit
import SwiftUI

/// Live location while the picker is open (When In Use).
@MainActor @Observable
final class LiveLocation: NSObject, CLLocationManagerDelegate {
    var location: CLLocation?
    var denied = false
    private let manager = CLLocationManager()

    func start() {
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
        switch manager.authorizationStatus {
        case .notDetermined: manager.requestWhenInUseAuthorization()
        case .denied, .restricted: denied = true
        default: manager.startUpdatingLocation()
        }
    }

    func stop() { manager.stopUpdatingLocation() }

    nonisolated func locationManagerDidChangeAuthorization(_ m: CLLocationManager) {
        let st = m.authorizationStatus
        Task { @MainActor in
            switch st {
            case .authorizedWhenInUse, .authorizedAlways: self.denied = false; self.manager.startUpdatingLocation()
            case .denied, .restricted: self.denied = true
            default: break
            }
        }
    }

    nonisolated func locationManager(_ m: CLLocationManager, didUpdateLocations l: [CLLocation]) {
        guard let last = l.last else { return }
        Task { @MainActor in self.location = last }
    }

    nonisolated func locationManager(_ m: CLLocationManager, didFailWithError e: Error) {}
}

/// A place the user can send.
struct PickedPlace: Identifiable, Hashable {
    let id = UUID()
    let name: String
    let detail: String
    let coordinate: CLLocationCoordinate2D
    let icon: String

    static func == (a: PickedPlace, b: PickedPlace) -> Bool { a.id == b.id }
    func hash(into h: inout Hasher) { h.combine(id) }

    init(_ item: MKMapItem) {
        name = item.name ?? String(localized: "مكان")
        let p = item.placemark
        detail = [p.thoroughfare, p.subLocality, p.locality].compactMap { $0 }.joined(separator: String(localized: "، "))
        coordinate = p.coordinate
        icon = PickedPlace.symbol(item.pointOfInterestCategory)
    }

    static func symbol(_ c: MKPointOfInterestCategory?) -> String {
        switch c {
        case .restaurant?, .bakery?, .cafe?: return "fork.knife"
        case .hospital?, .pharmacy?: return "cross.case"
        case .store?, .foodMarket?: return "bag"
        case .gasStation?, .evCharger?: return "fuelpump"
        case .park?: return "tree"
        case .school?, .university?: return "graduationcap"
        case .hotel?: return "bed.double"
        case .bank?, .atm?: return "banknote"
        default: return "mappin"
        }
    }
}

/// «+» → «الموقع»: full-screen map, recenter, drag to pick a point, current location with accuracy, nearby places, search.
struct LocationPickerSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var scheme
    let peerName: String
    /// lat, lon, label
    let onSend: (Double, Double, String?) -> Void

    @State private var live = LiveLocation()
    @State private var position: MapCameraPosition = .userLocation(fallback: .automatic)
    @State private var center: CLLocationCoordinate2D?
    @State private var moved = false              // the user dragged away from their location
    @State private var nearby: [PickedPlace] = []
    @State private var results: [PickedPlace] = []
    @State private var query = ""
    @State private var searchTask: Task<Void, Never>?
    @State private var nearbyFor: CLLocation?

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                mapArea.frame(maxHeight: .infinity)
                list.frame(maxHeight: .infinity)
            }
            .navigationTitle("الموقع")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } }
            }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: String(localized: "ابحث عن مكان"))
            .onChange(of: query) { _, q in search(q) }
        }
        .scrollEdgeEffectStyle(.soft, for: .all)
        .onAppear { live.start() }
        .onDisappear { live.stop(); searchTask?.cancel() }
        .onChange(of: live.location) { _, l in
            guard let l else { return }
            // nearby places once, and again after moving ~300 m
            if nearbyFor == nil || l.distance(from: nearbyFor!) > 300 { nearbyFor = l; loadNearby(l.coordinate) }
        }
    }

    var mapArea: some View {
        Map(position: $position) {
            UserAnnotation()
        }
        .mapStyle(.standard(pointsOfInterest: .all))
        .mapControls { MapCompass() }
        .onMapCameraChange(frequency: .onEnd) { ctx in
            center = ctx.region.center
            if let me = live.location?.coordinate {
                moved = CLLocation(latitude: me.latitude, longitude: me.longitude)
                    .distance(from: CLLocation(latitude: ctx.region.center.latitude, longitude: ctx.region.center.longitude)) > 25
            }
        }
        .overlay {
            // the center pin, shown once the map is away from the user's own location
            if moved {
                Image(systemName: "mappin")
                    .font(.system(size: 34, weight: .bold))
                    .foregroundStyle(.red)
                    .shadow(radius: 2)
                    .offset(y: -17)
                    .allowsHitTesting(false)
            }
        }
        .overlay(alignment: .bottomTrailing) {
            Button {
                withAnimation(.smooth) { position = .userLocation(fallback: .automatic) }
                moved = false
            } label: {
                Image(systemName: moved ? "location" : "location.fill").font(.title3).frame(width: 48, height: 48)
            }
            .glassEffect(.regular.interactive(), in: .circle)
            .accessibilityLabel("العودة إلى موقعك")
            .padding(12)
        }
        .environment(\.layoutDirection, .leftToRight)
    }

    var accuracy: String {
        guard let a = live.location?.horizontalAccuracy, a >= 0 else { return String(localized: "جارٍ تحديد الموقع…") }
        return String(localized: "دقة ±\(String(describing: Int(a.rounded()))) م")
    }

    var list: some View {
        List {
            if !query.trimmingCharacters(in: .whitespaces).isEmpty {
                Section("نتائج البحث") {
                    if results.isEmpty { Text("لا نتائج").foregroundStyle(.secondary) }
                    ForEach(results) { p in placeRow(p) }
                }
            } else {
                Section {
                    if moved, let c = center {
                        Button { send(c.latitude, c.longitude, nil) } label: {
                            row(icon: "mappin.circle.fill", tint: .red, title: String(localized: "إرسال هذا الموقع"), sub: String(localized: "النقطة في منتصف الخريطة"))
                        }
                    }
                    Button {
                        if let l = live.location { send(l.coordinate.latitude, l.coordinate.longitude, nil, reverse: true) }
                    } label: {
                        row(icon: "location.circle.fill", tint: .blue, title: String(localized: "إرسال موقعك الحالي"), sub: live.denied ? String(localized: "اسمح بالوصول إلى الموقع من «الإعدادات»") : accuracy)
                    }
                    .disabled(live.location == nil)
                } footer: {
                    Text("يُرسل الموقع إلى \(peerName) مشفّرًا من طرف لطرف، مرة واحدة وليس موقعًا مباشرًا.")
                }
                if !nearby.isEmpty {
                    Section("أماكن قريبة") { ForEach(nearby) { p in placeRow(p) } }
                }
            }
        }
        .listStyle(.insetGrouped)
    }

    func placeRow(_ p: PickedPlace) -> some View {
        Button { send(p.coordinate.latitude, p.coordinate.longitude, p.detail.isEmpty ? p.name : p.name + String(localized: "، ") + p.detail) } label: {
            row(icon: p.icon, tint: Theme.accent, title: p.name, sub: p.detail)
        }
    }

    func row(icon: String, tint: Color, title: String, sub: String) -> some View {
        HStack(spacing: 12) {
            Image(systemName: icon).font(.title3).foregroundStyle(.white)
                .frame(width: 38, height: 38).background(tint, in: .circle)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(Theme.plex("Medium", 16)).foregroundStyle(.primary).lineLimit(1)
                if !sub.isEmpty { Text(sub).font(Theme.plex("Regular", 13)).foregroundStyle(.secondary).lineLimit(1) }
            }
        }
    }

    func send(_ lat: Double, _ lon: Double, _ label: String?, reverse: Bool = false) {
        dismiss()
        if label != nil || !reverse { onSend(lat, lon, label); return }
        Task { @MainActor in
            let pm = try? await CLGeocoder().reverseGeocodeLocation(CLLocation(latitude: lat, longitude: lon)).first
            let name = pm.map { [$0.name, $0.locality].compactMap { $0 }.joined(separator: String(localized: "، ")) }
            onSend(lat, lon, name)
        }
    }

    func loadNearby(_ c: CLLocationCoordinate2D) {
        let req = MKLocalPointsOfInterestRequest(center: c, radius: 800)
        Task { @MainActor in
            guard let r = try? await MKLocalSearch(request: req).start() else { return }
            let me = CLLocation(latitude: c.latitude, longitude: c.longitude)
            nearby = r.mapItems
                .sorted { ($0.placemark.location?.distance(from: me) ?? 0) < ($1.placemark.location?.distance(from: me) ?? 0) }
                .prefix(25).map(PickedPlace.init)
        }
    }

    func search(_ q: String) {
        searchTask?.cancel()
        let text = q.trimmingCharacters(in: .whitespaces)
        guard !text.isEmpty else { results = []; return }
        let around = center ?? live.location?.coordinate
        searchTask = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(350))      // debounce typing
            if Task.isCancelled { return }
            let req = MKLocalSearch.Request()
            req.naturalLanguageQuery = text
            req.resultTypes = [.pointOfInterest, .address]
            if let around { req.region = MKCoordinateRegion(center: around, latitudinalMeters: 20_000, longitudinalMeters: 20_000) }
            let r = try? await MKLocalSearch(request: req).start()
            if Task.isCancelled { return }
            results = (r?.mapItems ?? []).prefix(30).map(PickedPlace.init)
        }
    }
}

/// Tapping a location bubble: the point on a full-screen map, «فتح في الخرائط» and «الاتجاهات».
struct LocationViewer: View {
    @Environment(\.dismiss) private var dismiss
    let lat: Double
    let lon: Double
    let place: String?
    @State private var position: MapCameraPosition

    init(lat: Double, lon: Double, place: String?) {
        self.lat = lat; self.lon = lon; self.place = place
        _position = State(initialValue: .region(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: lat, longitude: lon),
                                                                   latitudinalMeters: 800, longitudinalMeters: 800)))
    }

    var coordinate: CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: lat, longitude: lon) }

    var item: MKMapItem {
        let i = MKMapItem(placemark: MKPlacemark(coordinate: coordinate))
        i.name = place ?? String(localized: "الموقع")
        return i
    }

    var body: some View {
        NavigationStack {
            Map(position: $position) {
                Marker(place ?? String(localized: "الموقع"), coordinate: coordinate).tint(.red)
                UserAnnotation()
            }
            .mapControls { MapUserLocationButton(); MapCompass(); MapScaleView() }
            .environment(\.layoutDirection, .leftToRight)
            .ignoresSafeArea(edges: .bottom)
            .safeAreaInset(edge: .bottom) {
                VStack(spacing: 12) {
                    if let place { Text(place).font(Theme.plex("Medium", 15)).lineLimit(2).multilineTextAlignment(.center) }
                    HStack(spacing: 12) {
                        Button { item.openInMaps() } label: {
                            Label("فتح في الخرائط", systemImage: "map").frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.glass)
                        Button {
                            item.openInMaps(launchOptions: [MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeDefault])
                        } label: {
                            Label("الاتجاهات", systemImage: "arrow.triangle.turn.up.right.diamond.fill").frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.glassProminent)
                    }
                    .font(Theme.plex("Medium", 15))
                    .controlSize(.large)
                }
                .padding(16)
                .glassEffect(.regular, in: .rect(cornerRadius: 26))
                .padding(.horizontal, 12)
                .padding(.bottom, 8)
            }
            .navigationTitle("الموقع")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: { Image(systemName: "xmark") }.accessibilityLabel("إغلاق")
                }
            }
        }
    }
}
