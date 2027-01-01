import QtQuick

FocusScope {
    id: none
    required property var shell
    readonly property var s: shell.s
    readonly property var r: s.review ?? ({})
    function no() { shell.link.send({ "do": "go", "to": "ask" }) }
    Keys.onEscapePressed: no()
    Timer { running: true; interval: 800; onTriggered: send.enabled = true }
    Rectangle { anchors.fill: parent; color: Theme.tint; topRightRadius: none.shell.corner; bottomRightRadius: none.shell.corner }
    Item {
        anchors.fill: parent
        clip: true
        Art { x: parent.width - 420; y: Math.max(60, parent.height * 0.17); width: 440; page: Theme.page; piece: Theme.tint; edge: Theme.hole }
        Column {
            x: none.shell.edge
            y: Math.max(64, parent.height * 0.2)
            width: Math.min(520, parent.width - 480)
            spacing: 14
            Face { width: parent.width; text: qsTr("Nothing in your files matches"); font.pixelSize: 44; font.weight: Font.Bold; font.letterSpacing: -1; lineHeight: 1; Accessible.role: Accessible.AlertMessage; Accessible.name: text }
            Face { width: Math.min(440, parent.width); text: qsTr("You asked: \u201c%1\u201d").arg(none.r.question ?? ""); maximumLineCount: 4; elide: Text.ElideRight; font.pixelSize: 18; color: Theme.soft }
            Face { width: Math.min(440, parent.width); text: qsTr("Context finds words, not meanings. Try a word that you would find in the file itself."); font.pixelSize: 18 }
            Row {
                topPadding: 20
                spacing: 12
                Pill { objectName: "no"; focus: true; strong: true; text: qsTr("Try other words"); onClicked: none.no() }
                Pill { id: send; objectName: "yes"; visible: none.r.can_send ?? false; enabled: false; text: qsTr("Send without files"); onClicked: none.shell.link.send({ "do": "send", "number": none.r.number }) }
            }
        }
        Face { visible: none.r.can_send ?? false; anchors { left: parent.left; leftMargin: none.shell.edge; bottom: parent.bottom; bottomMargin: 34 } width: 460; color: Theme.soft; text: (none.r.rules === 1 ? qsTr("Without files, the model gets your question and 1 rule.") : qsTr("Without files, the model gets your question and %1 rules.").arg(none.r.rules ?? 0)) + " " + qsTr("It may answer from what it learned before, or guess.") + (none.s.message ? " " + none.s.message : "") }
    }
}
