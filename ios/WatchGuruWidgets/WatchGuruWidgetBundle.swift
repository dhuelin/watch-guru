import WidgetKit
import SwiftUI

/// The extension's entry point.
///
/// Up Next and Coming up (#281). Each further widget is a line here rather
/// than a second extension.
@main
struct WatchGuruWidgetBundle: WidgetBundle {
    var body: some Widget {
        UpNextWidget()
        ComingUpWidget()
    }
}
