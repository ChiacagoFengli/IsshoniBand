import SwiftUI

struct HelpView: View {
    var initial: String? = nil
    @State private var query = ""

    var body: some View {
        if let entry = GuideTopic.all.first(where: { $0.id == initial }) {
            GuidePage(topic: entry, showIndex: true)
        } else {
            let results = GuideTopic.all.filter { $0.matches(query) }
            let groups = results.reduce(into: [String]()) { names, item in
                if !names.contains(item.group) { names.append(item.group) }
            }
            List {
                ForEach(groups, id: \.self) { name in
                    Section(name) {
                        ForEach(results.filter { $0.group == name }) { topic in
                            GuideLink(topic: topic)
                        }
                    }
                }
            }
            .navigationTitle("使用帮助")
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always),
                        prompt: "搜索功能或问题")
            .overlay {
                if GuideTopic.all.isEmpty {
                    ContentUnavailableView("无法打开内置帮助", systemImage: "book.closed")
                } else if results.isEmpty {
                    ContentUnavailableView.search(text: query)
                }
            }
        }
    }
}

private struct GuideLink: View {
    let topic: GuideTopic
    var body: some View {
        NavigationLink { GuidePage(topic: topic) } label: {
            Label(topic.title, systemImage: topic.symbols[0]).padding(.vertical, 5)
        }
    }
}

struct GuidePage: View {
    let topic: GuideTopic
    var showIndex = false
    var body: some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 12) {
                    Text(topic.title).font(.title2.bold())
                    Label(topic.entry, systemImage: "mappin.and.ellipse").font(.subheadline).foregroundStyle(.secondary)
                    GuideDiagram(topic: topic)
                }.padding(.vertical, 6)
            }
            Section("操作步骤") {
                ForEach(topic.steps.indices, id: \.self) { i in
                    HStack(alignment: .top, spacing: 12) {
                        Text("\(i + 1)").font(.callout.bold()).foregroundStyle(Color.ink)
                            .frame(width: 26, height: 26).background(Color.mintBeat, in: Circle())
                        Text(topic.steps[i]).lineSpacing(4).fixedSize(horizontal: false, vertical: true)
                    }.padding(.vertical, 6)
                }
            }
            Section {
                Label { Text(topic.tip).lineSpacing(3) } icon: { Image(systemName: "lightbulb") }
                    .padding(.vertical, 4)
            }
            Section("相关帮助") {
                ForEach(topic.related, id: \.self) { id in
                    if let item = GuideTopic.all.first(where: { $0.id == id }) {
                        GuideLink(topic: item)
                    }
                }
                if showIndex {
                    NavigationLink { HelpView() } label: { Label("全部帮助", systemImage: "list.bullet") }
                }
            }
        }
        .navigationTitle(topic.group).navigationBarTitleDisplayMode(.inline)
    }
}

struct GuideDiagram: View {
    let topic: GuideTopic
    @Environment(\.dynamicTypeSize) private var type
    private var vertical: Bool { type.isAccessibilitySize }
    var body: some View {
        let layout = vertical ? AnyLayout(VStackLayout(spacing: 6)) : AnyLayout(HStackLayout(spacing: 1))
        VStack(spacing: 16) {
            example
            layout {
                ForEach(topic.labels.indices, id: \.self) { i in
                    if i != 0 {
                        Image(systemName: vertical ? "chevron.down" : "chevron.right").font(.caption2.bold())
                    }
                    VStack(spacing: 6) {
                        Image(systemName: topic.symbols[i]).font(.title3)
                            .frame(width: 40, height: 40).background(i == 1 ? Color.mintBeat : Color.white, in: Circle())
                        Text(topic.labels[i]).font(.caption.bold()).multilineTextAlignment(.center)
                            .fixedSize(horizontal: false, vertical: true)
                    }.frame(maxWidth: .infinity)
                }
            }
        }
        .padding(12).foregroundStyle(Color.ink)
        .background(Color(red: 0.88, green: 0.95, blue: 1), in: RoundedRectangle(cornerRadius: 16))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(topic.labels.joined(separator: "，然后"))
    }

    @ViewBuilder private var example: some View {
        switch topic.id {
        case "loop", "resume", "mark", "count", "gpanchor", "gprepeat", "gpflow", "gpview":
            HStack(spacing: 4) {
                ForEach(0..<8) { i in
                    Text("\(i % 4 + 1)").font(.caption.bold()).monospacedDigit()
                        .frame(maxWidth: .infinity, minHeight: 30)
                        .background(i == 0 || i == 4 ? Color.mintBeat : Color.white, in: RoundedRectangle(cornerRadius: 6))
                        .overlay(alignment: .leading) {
                            if i == 4 { Capsule().frame(width: 3).foregroundStyle(Color.ink) }
                        }
                }
            }.accessibilityHidden(true)
        case "tuner", "align", "preview", "drift", "delay", "detect", "calibrate":
            HStack(spacing: 2) {
                ForEach(0..<35) { index in
                    Capsule().fill(index == 17 ? Color.ink : Color.ice)
                        .frame(height: index == 17 ? 44 : CGFloat(6 + (index * 7) % 15 * 2))
                }
            }
        case "start", "gpteam", "transfer", "share", "members", "join":
            HStack(spacing: 10) {
                Image(systemName: "iphone").font(.title)
                Rectangle().frame(height: 1)
                Image(systemName: "wifi").font(.title3)
                Rectangle().frame(height: 1)
                Image(systemName: "ipad.landscape").font(.title)
            }.padding(.horizontal)
        case "appearance", "about", "settings", "update":
            BandLogo().frame(width: 52, height: 52)
        default:
            EmptyView()
        }
    }
}
