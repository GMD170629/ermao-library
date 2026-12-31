import SwiftUI
import UIKit
@preconcurrency import ErmaoShared

struct IosReaderExcerptOverlay: View {
    @ObservedObject var tools: IosReaderTextTools
    let palette: ReaderPalette

    var body: some View {
        ZStack {
            Color.clear.frame(width: 1, height: 1).allowsHitTesting(false)
            if let message = tools.message {
                Text(message).font(.subheadline)
                    .foregroundStyle(palette.foreground).padding(.horizontal, 16).padding(.vertical, 8)
                    .background(palette.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(palette.divider))
            }
        }
        .sheet(item: $tools.editor) { draft in
            if draft.mode == .mark, let id = draft.noteID {
                IosReaderMarkSheet(tools: tools, noteID: id, palette: palette)
            } else {
                IosReaderAnnotationEditor(tools: tools, draft: draft, palette: palette)
            }
        }
        .sheet(item: $tools.picture) { IosReaderQuoteDesigner(text: $0, palette: palette) }
    }
}

private struct IosReaderMarkSheet: View {
    @ObservedObject var tools: IosReaderTextTools
    @Environment(\.dynamicTypeSize) private var typeSize
    let noteID: String
    let palette: ReaderPalette

    var body: some View {
        let value = tools.state.annotation(id: noteID)
        let conflict = tools.state.conflicts.contains { $0.id == noteID }
        VStack(spacing: .space1) {
            ScrollView {
                VStack(spacing: .space1) {
                    if let value, !conflict {
                        IosReaderMarkedQuote(quote: value.quote, color: value.color, style: value.style, maxLines: 2)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        IosMarkChoices(
                            color: Binding(get: { value.color }, set: { tools.restyle(noteID, color: $0) }),
                            style: Binding(get: { value.style }, set: { tools.restyle(noteID, style: $0) }),
                            palette: palette, filtering: false
                        )
                        if tools.storageFailed { Text("reader.notes.not_saved").font(.footnote) }
                    } else {
                        Text("reader.notes.existing").font(.footnote)
                    }
                }
            }.scrollBounceBehavior(.basedOnSize)
            ReaderActionRow(palette: palette) {
                Button("reader.notes.write", systemImage: "pencil") { tools.edit(noteID, writing: true) }
                    .disabled(value == nil || conflict)
                Button("reader.notes.done", systemImage: "checkmark") { tools.editor = nil }
            }
        }
        .padding(.horizontal, .space2).padding(.vertical, .space1)
        .foregroundStyle(palette.foreground)
        .readerActionSheet("reader.notes.marked", palette: palette)
        .presentationDetents(typeSize.isAccessibilitySize ? [.large] : [.height(300), .large])
    }
}

private struct ReaderWave: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        var x = rect.minX
        var peak: CGFloat = 2
        path.move(to: CGPoint(x: x, y: rect.midY))
        while x < rect.maxX {
            let end = min(x + 4, rect.maxX)
            path.addQuadCurve(to: CGPoint(x: end, y: rect.midY), control: CGPoint(x: (x + end) / 2, y: rect.midY + peak))
            x = end
            peak = -peak
        }
        return path
    }
}

struct IosReaderMarkedQuote: View {
    let quote: String
    let color: String
    let style: String
    var maxLines: Int? = 4

    var body: some View {
        let tint = Color(hex: ReaderMarks.shared.tint(color: color))
        var excerpt = AttributedString(quote)
        if style == "highlight" { excerpt.backgroundColor = tint.opacity(0.3) }
        return Text(excerpt)
            .underline(style == "underline", color: tint)
            .strikethrough(style == "strike", color: tint)
            .lineLimit(maxLines).multilineTextAlignment(.leading)
            .overlay(alignment: .bottom) {
                if style == "wavy" { ReaderWave().stroke(tint, lineWidth: 1.5).frame(height: 4) }
            }
    }
}

struct IosMarkChoices: View {
    @Binding var color: String
    @Binding var style: String
    let palette: ReaderPalette
    let filtering: Bool
    var compact = false
    @Environment(\.dynamicTypeSize) private var typeSize

    private var colors: some View {
        let size = compact ? CGFloat(ReaderSettingMetrics.themeSwatchSize) : 30
        return HStack(spacing: 0) {
            ForEach(ReaderMarks.shared.colors, id: \.self) { name in
                Button { color = filtering && color == name ? "" : name } label: {
                    Circle().fill(Color(hex: ReaderMarks.shared.tint(color: name))).frame(width: size, height: size)
                        .overlay {
                            if name == color {
                                Image(systemName: "checkmark")
                                    .font(compact ? .system(size: CGFloat(ReaderSettingMetrics.settingCheckSize)) : .caption.bold())
                                    .foregroundStyle(.black)
                            }
                        }
                        .padding(4).overlay(Circle().stroke(palette.foreground, lineWidth: name == color ? 2 : 0))
                        .frame(minWidth: .iosMinimumTouchTarget, maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(Text(LocalizedStringKey("reader.notes." + name)))
                .accessibilityAddTraits(color == name ? .isSelected : [])
            }
            if filtering {
                Button { color = ""; style = "" } label: {
                    Image(systemName: "arrow.counterclockwise")
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                }
                .foregroundStyle(palette.secondary).accessibilityLabel(Text("reader.notes.reset"))
                .disabled(color.isEmpty && style.isEmpty)
            }
        }
    }

    var body: some View {
        VStack(spacing: 4) {
            ViewThatFits(in: .horizontal) {
                colors
                ScrollView(.horizontal, showsIndicators: false) { colors }
            }
            let styles = ReaderMarks.shared.styles
            let columns = typeSize.isAccessibilitySize ? 2 : styles.count
            let shape = RoundedRectangle(cornerRadius: CGFloat(GeneratedDesignTokens.Radii.control))
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: .space1), count: columns), spacing: .space1) {
                ForEach(styles, id: \.self) { kind in
                    Button { style = filtering && style == kind ? "" : kind } label: {
                        IosReaderMarkedQuote(
                            quote: NSLocalizedString("reader.notes." + kind, comment: ""),
                            color: color.isEmpty ? "yellow" : color, style: kind
                        )
                        .appTextStyle(.label)
                        .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                        .background(style == kind ? palette.accent.opacity(0.12) : .clear, in: shape)
                        .overlay(shape.stroke(style == kind ? palette.accent : palette.divider))
                    }
                    .accessibilityAddTraits(style == kind ? .isSelected : [])
                }
            }
        }.buttonStyle(.plain)
    }
}

struct IosReaderAnnotationEditor: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var tools: IosReaderTextTools
    let draft: IosReaderDraft
    let palette: ReaderPalette
    @State private var bodyText: String
    @State private var tags: String
    @State private var color: String
    @State private var style: String
    @State private var expanded = false
    @State private var discard = false
    @State private var delete = false
    @State private var failed = false
    @State private var picture: IosReaderQuote?
    @FocusState private var focused: Bool

    let parent: LocalizedStringKey?
    @State private var showingSearch = false
    private var title: LocalizedStringKey { draft.mode == .write ? "reader.notes.write" : "reader.notes.edit" }

    init(tools: IosReaderTextTools, draft: IosReaderDraft, palette: ReaderPalette, parent: LocalizedStringKey? = nil) {
        self.parent = parent
        self.tools = tools
        self.draft = draft
        self.palette = palette
        _bodyText = State(initialValue: draft.value.body)
        _tags = State(initialValue: draft.value.tags.joined(separator: ", "))
        _color = State(initialValue: draft.value.color)
        _style = State(initialValue: draft.value.style)
    }

    private var dirty: Bool {
        draft.value.body != bodyText || draft.value.color != color || draft.value.style != style ||
            ReaderMarks.shared.tags(text: tags) != draft.value.tags
    }

    private var changed: Bool {
        guard let id = draft.noteID else { return false }
        return tools.state.conflicts.contains(where: { $0.id == id }) ||
            tools.state.annotation(id: id) != draft.value
    }

    private var value: ReaderAnnotation {
        draft.value.edited(color: color, style: style, body: bodyText, tags: tags, now: IosReaderTextTools.now)
    }

    private var actions: some View {
        Menu {
            Button("reader.notes.copy", systemImage: "doc.on.doc") { tools.copy(draft.value) }
            Button("reader.notes.image", systemImage: "photo") { picture = tools.quoteImage(draft.value) }
        } label: {
            PanelIcon(symbol: "ellipsis.circle")
        }.accessibilityLabel(Text("reader.notes.more"))
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text(draft.value.chapter).font(.caption).foregroundStyle(palette.secondary)
                    Spacer()
                    actions
                }
                Button { expanded.toggle() } label: {
                    IosReaderMarkedQuote(quote: draft.value.quote, color: color, style: style, maxLines: expanded ? nil : 4)
                }.buttonStyle(.plain)
                if draft.value.anchor.edition != tools.edition {
                    Text("reader.notes.previous_version").font(.footnote).foregroundStyle(palette.secondary)
                }
                IosMarkChoices(color: $color, style: $style, palette: palette, filtering: false)
                TextField("reader.notes.thoughts", text: $bodyText, axis: .vertical).lineLimit(3...)
                    .focused($focused).padding(12).background(palette.surface, in: RoundedRectangle(cornerRadius: 12))
                    .accessibilityLabel(Text("reader.notes.comment")).accessibilityIdentifier("reader.note.body")
                TextField("reader.notes.tags", text: $tags).padding(12)
                    .background(palette.surface, in: RoundedRectangle(cornerRadius: 12))
                if changed { Text("reader.notes.existing").font(.footnote) }
                if failed || tools.storageFailed { Text("reader.notes.not_saved").font(.footnote) }
            }.padding()
        }
        .scrollDismissesKeyboard(.interactively)
        .background(palette.background.ignoresSafeArea()).foregroundStyle(palette.foreground, palette.secondary)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            ReaderActionRow(palette: palette) {
                if draft.noteID != nil && !changed {
                    Button(role: .destructive) { delete = true } label: { Label("reader.notes.delete", systemImage: "trash") }
                        .accessibilityLabel(Text("reader.notes.remove"))
                }
                if let id = draft.noteID, !dirty && !changed {
                    let current = draft.value.anchor.edition == tools.edition && tools.pdf?.boxes(for: draft.value).isEmpty != true
                    Button(LocalizedStringKey(current ? "reader.notes.go" : "reader.notes.locate"),
                           systemImage: current ? "book" : "magnifyingglass") {
                        Task {
                            if await tools.preview(draft.value, id: id) {
                                tools.editor = nil
                            } else {
                                tools.search(IosReaderQuery(keyword: draft.value.quote), immediate: true)
                                showingSearch = true
                            }
                        }
                    }
                }
                Button(LocalizedStringKey(changed ? "reader.notes.as_new" : "reader.notes.save"), systemImage: "checkmark") {
                    let id = changed ? ReaderMarks.shared.doNewId() : (draft.noteID ?? ReaderMarks.shared.doNewId())
                    if tools.save(id, value) {
                        dismiss()
                        tools.feedback(String(localized: "reader.notes.saved"))
                    } else { failed = true }
                }
                .buttonStyle(PanelActionStyle(palette: palette, prominent: true))
                .accessibilityIdentifier("reader.note.save")
            }
            .padding(.horizontal, .space2).padding(.vertical, .space1)
            .background(palette.surface)
        }
        .onAppear { focused = draft.mode == .write }
        .readerActionSheet(title, parent: parent, palette: palette, onClose: {
            if dirty { discard = true } else { dismiss() }
        })
        .presentationDetents([.medium, .large])
        .interactiveDismissDisabled(dirty)
        .sheet(isPresented: $discard) {
            ReaderConfirmation(title: "reader.notes.discard", message: Text("reader.notes.confirm_discard"),
                               parent: title, palette: palette, cancel: { discard = false }) {
                discard = false
                tools.editor = nil
            }
        }
        .sheet(isPresented: $delete) {
            ReaderConfirmation(title: "reader.notes.delete", message: Text("reader.notes.confirm_delete"),
                               parent: title, palette: palette, cancel: { delete = false }) {
                delete = false
                if let id = draft.noteID, !changed, tools.remove([id]) {
                    tools.editor = nil
                    tools.feedback(String(localized: "reader.notes.deleted"))
                } else { failed = true }
            }
        }
        .sheet(item: $picture) { IosReaderQuoteDesigner(text: $0, palette: palette, parent: title) }
        .sheet(isPresented: $showingSearch) {
            IosReaderSearchView(tools: tools, palette: palette, parent: title)
                .presentationDetents([.large])
        }
    }
}
