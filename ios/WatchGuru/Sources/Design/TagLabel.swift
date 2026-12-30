import SwiftUI

/// A few words in capitals on a tint: "New season", "New".
struct TagLabel: View {
    let text: String
    var colour = Color.accentColor
    var background = Color.accentColor.opacity(0.14)

    var body: some View {
        Text(text)
            .font(.caption2.weight(.heavy))
            .textCase(.uppercase)
            .padding(.horizontal, 7)
            .padding(.vertical, 2)
            .foregroundStyle(colour)
            .background(background, in: RoundedRectangle(cornerRadius: 6))
    }
}
