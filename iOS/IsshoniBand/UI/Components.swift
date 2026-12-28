import SwiftUI
import UniformTypeIdentifiers

enum Palette: String, Codable, CaseIterable, Identifiable {
    case sea = "薄荷蓝"
    case dawn = "落日橙"
    case lilac = "丁香紫"
    case leaf = "青柠绿"
    var id: String { rawValue }
    var primary: Color {
        switch self {
        case .sea: return .mintBeat
        case .dawn: return Color(red: 1, green: 0.78, blue: 0.52)
        case .lilac: return Color(red: 0.81, green: 0.74, blue: 1)
        case .leaf: return Color(red: 0.7, green: 0.90, blue: 0.57)
        }
    }
    var secondary: Color {
        switch self {
        case .sea: return .ice
        case .dawn: return Color(red: 1, green: 0.70, blue: 0.70)
        case .lilac: return Color(red: 0.64, green: 0.83, blue: 1)
        case .leaf: return .mintBeat
        }
    }
    var tint: Color {
        switch self {
        case .sea: return Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? .systemTeal : UIColor(red: 0, green: 0.39, blue: 0.55, alpha: 1) })
        case .dawn: return .orange
        case .lilac: return .purple
        case .leaf: return .green
        }
    }
}

struct Record: View {
    var label: Color = .ice
    var body: some View {
        Canvas { context, size in
            let n = min(size.width, size.height)
            let rect = CGRect(x: 0, y: 0, width: n, height: n)
            let center = CGPoint(x: n / 2, y: n / 2)
            let shade = Color(red: 0.06, green: 0.06, blue: 0.09)
            let light = Color(red: 0.26, green: 0.27, blue: 0.31)
            context.fill(Path(ellipseIn: rect), with: .conicGradient(
                Gradient(colors: [shade, .black, light, shade, .black, light, shade]), center: center, angle: .degrees(15)))
            for i in 1..<29 {
                let d = n * CGFloat(i) / 100
                let inset = rect.insetBy(dx: d, dy: d)
                context.stroke(Path(ellipseIn: inset), with: .color(.white.opacity(i % 4 == 0 ? 0.17 : 0.065)), lineWidth: 0.5)
            }
            let disc = rect.insetBy(dx: n * 0.32, dy: n * 0.32)
            context.fill(Path(ellipseIn: disc), with: .color(label))
            context.stroke(Path(ellipseIn: disc.insetBy(dx: n * 0.035, dy: n * 0.035)), with: .color(.black.opacity(0.3)), lineWidth: 0.5)
            context.fill(Path(ellipseIn: rect.insetBy(dx: n * 0.462, dy: n * 0.462)), with: .color(shade))
            context.fill(Path(ellipseIn: rect.insetBy(dx: n * 0.488, dy: n * 0.488)), with: .color(.white))
        }.aspectRatio(1, contentMode: .fit).accessibilityHidden(true)
    }
}

struct BandLogo: View {
    var body: some View {
        Canvas { context, size in
            let n = min(size.width, size.height)
            let k = n / 64
            context.scaleBy(x: k, y: k)
            context.fill(Path(roundedRect: CGRect(x: 0, y: 0, width: 64, height: 64), cornerRadius: 16), with: .color(.white))
            var lines = Path()
            for (x, y, length) in [(12,20,9), (41,20,7), (8,32,12), (50,32,6), (16,44,5), (41,44,11)] {
                lines.move(to: CGPoint(x: x, y: y))
                lines.addLine(to: CGPoint(x: x + length, y: y))
            }
            for (width, color) in [(7.0, Color.ink.opacity(0.65)), (5.5, Color.mintBeat)] {
                context.stroke(lines, with: .color(color), style: StrokeStyle(lineWidth: width, lineCap: .round))
            }
            var play = Path()
            play.move(to: CGPoint(x: 27, y: 20))
            play.addLine(to: CGPoint(x: 44, y: 32))
            play.addLine(to: CGPoint(x: 27, y: 44))
            play.closeSubpath()
            context.fill(play, with: .color(.ice))
            context.stroke(play, with: .color(.ink.opacity(0.65)), style: StrokeStyle(lineWidth: 1, lineJoin: .round))
        }.aspectRatio(1, contentMode: .fit).accessibilityHidden(true)
    }
}

struct BandButton: ButtonStyle {
    var color: Color = .mintBeat
    var height: CGFloat = 50
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.headline).lineLimit(1).minimumScaleFactor(0.7)
            .foregroundStyle(Color.ink).frame(maxWidth: .infinity, minHeight: height)
            .padding(.horizontal, 5)
            .background(color, in: Capsule())
            .overlay(Capsule().stroke(Color.ink.opacity(0.25), lineWidth: 0.8))
            .opacity(enabled ? (configuration.isPressed ? 0.68 : 1) : 0.42)
    }
}

struct BandPanel<Content: View>: View {
    var spacing: CGFloat = 12
    @ViewBuilder let content: () -> Content
    var body: some View {
        VStack(alignment: .leading, spacing: spacing, content: content)
            .padding(16).frame(maxWidth: .infinity, alignment: .leading)
            .background(Color(uiColor: .secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 24))
    }
}

struct IconRow: View {
    var label: String
    var symbol: String
    var detail = ""
    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: symbol).font(.title3).frame(width: 25).accessibilityHidden(true)
            Text(label).font(.body.weight(.medium))
            Spacer(minLength: 5)
            if !detail.isEmpty { Text(detail).font(.subheadline).foregroundStyle(.secondary).lineLimit(1) }
            Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(.tertiary)
        }.frame(minHeight: 50).contentShape(Rectangle())
    }
}

struct Modal<Content: View>: View {
    @Environment(\.dismiss) private var dismiss
    let title: String
    @ViewBuilder let content: () -> Content
    var body: some View {
        NavigationStack {
            content()
                .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("完成") { dismiss() } } }
        }.bandAlert()
    }
}

private struct BandAlert: ViewModifier {
    @EnvironmentObject var model: BandModel
    func body(content: Content) -> some View {
        content.alert("一休尼帮多", isPresented: Binding(get: { model.warning != nil }, set: { if !$0 { model.warning = nil } })) {
            Button("知道了", role: .cancel) { model.warning = nil }
        } message: { Text(model.warning ?? "") }
    }
}

extension View {
    func bandAlert() -> some View { modifier(BandAlert()) }
    func paper() -> some View {
        background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
    }
}

struct NamePrompt: ViewModifier {
    @Binding var showing: Bool
    let title: String
    let initial: String
    let accept: (String) -> Void
    @State private var text = ""
    func body(content: Content) -> some View {
        content.onChange(of: showing, initial: true) { _, open in if open { text = initial } }
            .alert(title, isPresented: $showing) {
                TextField("名称", text: $text)
                Button("取消", role: .cancel) { }
                Button("保存") { accept(text.trimmed) }.disabled(text.trimmed.isEmpty)
            }
    }
}

extension View {
    func namePrompt(_ title: String, open: Binding<Bool>, initial: String = "", accept: @escaping (String) -> Void) -> some View {
        modifier(NamePrompt(showing: open, title: title, initial: initial, accept: accept))
    }
}

struct LocalRow: View {
    let file: LocalFile
    var compact = false
    var body: some View {
        HStack(spacing: 12) {
            if file.isScore {
                Text("GP").font(.caption.bold()).foregroundStyle(Color.ink)
                    .frame(width: 42, height: 42).background(Color.ice, in: Circle())
            } else { Record(label: .mintBeat).frame(width: 42, height: 42) }
            VStack(alignment: .leading, spacing: 3) {
                Text(file.name).font(.body.weight(.medium)).lineLimit(1).truncationMode(.middle)
                if let gp = file.gp {
                    Text("\(gp.tracks.count) 个声部 · \(gp.bars.count) 小节").font(.caption).foregroundStyle(.secondary)
                } else {
                    Text(file.kind + " · " + timeText(file.duration) + (compact ? "" : " · " + file.sizeText))
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: 0)
        }.contentShape(Rectangle())
    }
}

struct FileImport: ViewModifier {
    @Binding var show: Bool
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var library: Library
    let complete: (Receipt) -> Void
    func body(content: Content) -> some View {
        content.fileImporter(isPresented: $show, allowedContentTypes: [.data], allowsMultipleSelection: true) { result in
            Task { @MainActor in
                do {
                    let urls = try result.get()
                    guard !urls.isEmpty else { return }
                    let receipt = try await library.importURLs(urls)
                    complete(receipt)
                } catch { model.warn(error) }
            }
        }
    }
}
extension View {
    func libraryImporter(_ open: Binding<Bool>, complete: @escaping (Receipt) -> Void) -> some View {
        modifier(FileImport(show: open, complete: complete))
    }
}
