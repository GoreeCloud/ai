import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Shapes

FocusScope {
    id: review
    required property var shell
    readonly property var s: shell.s
    readonly property var r: s.review ?? ({})
    property string way: "easy"
    readonly property var files: (r.parts ?? []).filter(p => !p.rule)
    function no() { shell.link.send({ "do": "go", "to": "ask" }) }
    Keys.onEscapePressed: no()
    Component.onCompleted: settle.start()
    Timer { id: settle; interval: 800; onTriggered: send.enabled = true }
    Rectangle { anchors.fill: parent; color: Theme.tint; topRightRadius: review.shell.corner; bottomRightRadius: review.shell.corner }
    Face { id: title; x: review.shell.edge; y: 44; text: qsTr("Send this to the model?"); font.pixelSize: 36; font.weight: Font.Bold; font.letterSpacing: -0.8; lineHeight: 1 }
    Face { id: where; anchors { left: title.left; right: parent.right; rightMargin: review.shell.edge; top: title.bottom; topMargin: 6 } text: qsTr("%1 at %2, on this computer, gets it for this one question.").arg(review.s.profile?.model ?? "").arg(review.s.profile?.endpoint ?? ""); font.pixelSize: 17; color: Theme.soft }
    Item {
        id: sheet
        anchors { left: title.left; right: side.left; rightMargin: review.shell.tight ? 24 : 40; top: where.bottom; topMargin: 22; bottom: foot.top }
        readonly property real cut: 54
        Shape {
            anchors.fill: parent
            preferredRendererType: Shape.CurveRenderer
            ShapePath {
                strokeWidth: -1
                fillColor: Theme.sheet
                startX: 24; startY: 0
                PathLine { x: sheet.width - sheet.cut; y: 0 }
                PathLine { x: sheet.width; y: sheet.cut }
                PathLine { x: sheet.width; y: sheet.height }
                PathLine { x: 0; y: sheet.height }
                PathLine { x: 0; y: 24 }
                PathArc { x: 24; y: 0; radiusX: 24; radiusY: 24 }
            }
            ShapePath {
                strokeWidth: -1
                fillColor: Theme.fold
                startX: sheet.width - sheet.cut; startY: 0
                PathLine { x: sheet.width; y: sheet.cut }
                PathLine { x: sheet.width - sheet.cut + 16; y: sheet.cut }
                PathArc { x: sheet.width - sheet.cut; y: sheet.cut - 16; radiusX: 16; radiusY: 16 }
                PathLine { x: sheet.width - sheet.cut; y: 0 }
            }
        }
        Flickable {
            id: flick
            objectName: "sheet"
            anchors { fill: parent; leftMargin: 30; rightMargin: 14; topMargin: 6 }
            clip: true
            boundsBehavior: Flickable.StopAtBounds
            contentWidth: width
            contentHeight: (review.way === "easy" ? easy.height : exact.height) + 56
            activeFocusOnTab: true
            Accessible.role: Accessible.Pane
            Accessible.name: qsTr("What would be sent")
            Keys.onDownPressed: contentY = Math.min(Math.max(0, contentHeight - height), contentY + 60)
            Keys.onUpPressed: contentY = Math.max(0, contentY - 60)
            ScrollBar.vertical: ScrollBar {
                topPadding: sheet.cut
                policy: flick.contentHeight > flick.height ? ScrollBar.AlwaysOn : ScrollBar.AlwaysOff
                contentItem: Rectangle { implicitWidth: 8; radius: 4; color: flick.activeFocus ? Theme.action : Theme.hole }
            }
            Column {
                id: easy
                visible: review.way === "easy"
                y: 26
                width: parent.width - 50
                spacing: 34
                Repeater {
                    model: review.files
                    Column {
                        id: part
                        required property var modelData
                        width: parent.width
                        spacing: 12
                        Flow {
                            width: parent.width
                            spacing: 14
                            bottomPadding: 6
                            Face { id: name; text: part.modelData.name; font.pixelSize: 28; font.weight: Font.Bold; font.letterSpacing: -0.4; width: Math.min(implicitWidth, part.width); elide: Text.ElideRight; wrapMode: Text.NoWrap }
                            Face { id: place; text: part.modelData.place; color: Theme.soft; topPadding: 12; wrapMode: Text.NoWrap }
                        }
                        Repeater {
                            model: part.modelData.rows
                            Item {
                                id: line
                                required property var modelData
                                width: part.width
                                height: words.height
                                Face { width: 34; horizontalAlignment: Text.AlignRight; anchors.baseline: words.baseline; text: line.modelData.n || ""; font.pixelSize: 14; color: Theme.soft; wrapMode: Text.NoWrap }
                                Text {
                                    id: words
                                    x: 52
                                    width: parent.width - 52
                                    wrapMode: Text.Wrap
                                    color: Theme.text
                                    // The words were made safe by GoreeCloud AI. Only its two marks are turned into markup here.
                                    textFormat: Text.RichText
                                    text: "<p style='white-space:pre-wrap;line-height:150%;margin:0'>" + line.modelData.html.replace(/\x01/g, "<span style='background-color:" + Theme.mark + "'>").replace(/\x02/g, "</span>") + "</p>"
                                    font.pixelSize: line.modelData.head === 1 ? 20 : line.modelData.head ? 18 : 19
                                    font.weight: line.modelData.head ? Font.DemiBold : Font.Normal
                                }
                            }
                        }
                        Face { visible: (part.modelData.rest ?? 0) > 0; x: 52; topPadding: 8; text: part.modelData.rest === 1 ? qsTr("The other line stays in the file.") : qsTr("The other %1 lines stay in the file.").arg(part.modelData.rest ?? 0); color: Theme.soft }
                    }
                }
            }
            Face {
                id: exact
                objectName: "exact"
                visible: review.way === "exact"
                y: 26
                width: parent.width - 50
                text: review.r.exact ?? ""
                font.family: "monospace"
                font.pixelSize: 14
                lineHeight: 1.3
            }
        }
    }
    Column {
        id: side
        anchors { right: parent.right; rightMargin: review.shell.edge; top: sheet.top }
        width: review.shell.tight ? 236 : 276
        Choice { objectName: "way"; options: [{ value: "easy", text: qsTr("Easy to read") }, { value: "exact", text: qsTr("Exact text") }]; value: review.way; onChosen: v => { review.way = v; flick.contentY = 0 } }
        Item { width: 1; height: 22 }
        Face { text: qsTr("The model gets"); font.pixelSize: 16; font.weight: Font.Bold; bottomPadding: 10 }
        Flickable {
            width: parent.width
            height: Math.min(contentHeight, sheet.height - 215)
            id: gets
            contentHeight: list.height
            ScrollBar.vertical: ScrollBar { policy: gets.contentHeight > gets.height + 1 ? ScrollBar.AlwaysOn : ScrollBar.AlwaysOff; contentItem: Rectangle { implicitWidth: 6; radius: 3; color: Theme.hole } }
            clip: true
            boundsBehavior: Flickable.StopAtBounds
            Column {
                id: list
                width: gets.width - (gets.contentHeight > gets.height + 1 ? 14 : 0)
                PartRow { width: parent.width; icon: "ask"; title: qsTr("Your question"); note: qsTr("As you wrote it") }
                Repeater { model: review.r.parts ?? []; PartRow { required property var modelData; width: list.width; icon: modelData.rule ? "rule" : "file"; title: modelData.name; note: modelData.place; side: modelData.size } }
            }
        }
        Rectangle { width: parent.width; height: 1; color: Theme.line }
        Face { width: parent.width; topPadding: 14; font.pixelSize: 14; color: Theme.soft; text: qsTr("A hidden order in a file can mislead the model. GoreeCloud AI cannot tell whether that server passes text on.") }
    }
    Rectangle {
        id: foot
        anchors { left: parent.left; right: parent.right; bottom: parent.bottom }
        height: 94
        color: Theme.canvas
        bottomRightRadius: review.shell.corner
        Row {
            id: choices
            x: review.shell.edge
            anchors.verticalCenter: parent.verticalCenter
            spacing: 12
            Pill { objectName: "no"; focus: true; text: qsTr("Don't send"); onClicked: review.no() }
            Pill { id: send; objectName: "yes"; enabled: false; strong: true; text: qsTr("Send once"); onClicked: review.shell.link.send({ "do": "send", "number": review.r.number }) }
        }
        Face { anchors { left: choices.right; leftMargin: 24; right: parent.right; rightMargin: review.shell.edge; verticalCenter: parent.verticalCenter } objectName: "review-note"; horizontalAlignment: Text.AlignRight; text: review.s.message || qsTr("You are asked again for the next question."); color: review.s.message ? Theme.text : Theme.soft; font.weight: review.s.message ? Font.Medium : Font.Normal }
    }
}
