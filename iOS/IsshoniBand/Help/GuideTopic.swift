import Foundation

struct GuideTopic: Decodable, Identifiable {
    let id: String
    let title: String
    let group: String
    let entry: String
    let labels: [String]
    let symbols: [String]
    let steps: [String]
    let tip: String
    let keywords: String
    let related: [String]

    static func load(_ url: URL) throws -> [GuideTopic] {
        let topics = try JSONDecoder().decode([Self].self, from: Data(contentsOf: url))
        let ids = Set(topics.map(\.id))
        guard !topics.isEmpty, ids.count == topics.count,
              topics.allSatisfy({ topic in
                  topic.labels.count == 3 && topic.steps.count == 3 && topic.symbols.count == 3 &&
                  !topic.title.isEmpty && !topic.group.isEmpty && !topic.entry.isEmpty &&
                  !topic.id.isEmpty && !topic.tip.isEmpty &&
                  (topic.labels + topic.steps + topic.symbols).allSatisfy { !$0.isEmpty } &&
                  topic.related.allSatisfy { $0 != topic.id && ids.contains($0) }
              }) else { throw CocoaError(.fileReadCorruptFile) }
        return topics
    }

    static let all: [GuideTopic] = {
        guard let file = Bundle.main.url(forResource: "Guide", withExtension: "json") else { return [] }
        return (try? load(file)) ?? []
    }()

    func matches(_ query: String) -> Bool {
        let text = ([title, group, entry, tip, keywords] + labels + steps).joined(separator: " ")
        return query.split(whereSeparator: { $0.isWhitespace }).allSatisfy {
            text.localizedCaseInsensitiveContains(String($0))
        }
    }
}
