import SwiftUI

/// Narrows Live TV by check result, country, language and quality, as far as the channels say them.
struct ChannelFilterSheet: View {
    @Binding var filter: ChannelFilter
    /// Of the chosen group, before filtering.
    var channels: [XCChannel]
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let facets = filter.facets(in: channels)
        NavigationStack {
            List {
                #if os(tvOS)
                // Live TV has no search field there.
                Section { TextField("Name or number", text: $filter.query) }
                #endif
                Section {
                    ForEach(facets) { facet in
                        Picker(facet.title.localizedUI, selection: pick(facet)) {
                            Text("Any").tag("")
                            ForEach(filter.options(facet, in: channels)) { Text(verbatim: "\($0.name) (\($0.count))").tag($0.value) }
                        }
                        .pickerStyle(.navigationLink)
                    }
                    if facets.isEmpty {
                        Text("These channels don't say their country, language or quality.").foregroundStyle(Theme.secondaryText)
                    }
                } footer: {
                    if facets.contains(.state) {
                        Text("From the last check on your sync server. A channel that refused your server may still play here.")
                    }
                }
                Section {
                    Text(ChannelFilter.counted(filter.apply(channels).count)).foregroundStyle(Theme.secondaryText)
                    #if os(tvOS)
                    Button("Done") { dismiss() }
                    #endif
                    if filter.isActive { Button("Clear filters", role: .destructive) { filter = ChannelFilter() } }
                }
            }
            .navigationTitle("Filter channels")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            #endif
        }
    }

    private func pick(_ facet: ChannelFacet) -> Binding<String> {
        Binding(get: { filter.picks[facet] ?? "" }, set: { filter.picks[facet] = $0.isEmpty ? nil : $0 })
    }
}
