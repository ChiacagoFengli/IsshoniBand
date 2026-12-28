import Foundation

struct GpFrame: Equatable, Encodable {
    let type = "frame"
    var bar = -1
    var visit = -1
    var beat = 0.0
    var follow = false
    var resume = false
    var period = 0.0
    var waiting = false
    var loop: [Double]?
    var wrapped = false
    init(place: GpPlace? = nil, follow: Bool = false, resume: Bool = false, step: Double = 0,
         waiting: Bool = false, loop: [Double]? = nil, wrapped: Bool = false) {
        if let place {
            bar = place.bar
            visit = place.visit
            beat = floor(place.beat * 10000) / 10000
            period = step.isFinite && step > 0 ? step / 1000 : 0
        }
        self.follow = follow
        self.resume = resume
        self.loop = loop
        self.waiting = waiting
        self.wrapped = wrapped
    }
}
