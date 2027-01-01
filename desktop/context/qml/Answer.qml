import QtQuick
import QtQuick.Controls.Basic

FocusScope {
    id: answer
    required property var shell
    readonly property var s: shell.s
    property bool copied: false
    Rectangle { anchors.fill: parent; color: Theme.canvas; topRightRadius: answer.shell.corner; bottomRightRadius: answer.shell.corner }
    Item {
        anchors.fill: parent
        clip: true
        Art { visible: answer.height > 640 && body.contentHeight < 420; x: parent.width - 360; y: parent.height - 430; width: 420; page: Theme.dark ? Theme.rail : Theme.tint; piece: Theme.lime }
        Flickable {
            id: body
            anchors { left: parent.left; right: parent.right; top: parent.top; bottom: buttons.top; leftMargin: answer.shell.edge; rightMargin: 24; topMargin: 64; bottomMargin: 24 }
            contentHeight: words.height
            contentWidth: width
            clip: true
            boundsBehavior: Flickable.StopAtBounds
            ScrollBar.vertical: ScrollBar { policy: body.contentHeight > body.height ? ScrollBar.AlwaysOn : ScrollBar.AlwaysOff; contentItem: Rectangle { implicitWidth: 8; radius: 4; color: Theme.hole } }
            Column {
                id: words
                width: Math.min(800, body.width - 32)
                Face { width: parent.width; text: answer.s.review?.question ?? ""; font.pixelSize: 17; color: Theme.soft; maximumLineCount: 3; elide: Text.ElideRight }
                Item { width: 1; height: 14 }
                TextEdit {
                    objectName: "answer"
                    width: parent.width
                    text: answer.s.answer ?? ""
                    textFormat: TextEdit.PlainText
                    readOnly: true
                    selectByMouse: true
                    activeFocusOnTab: true
                    wrapMode: TextEdit.Wrap
                    color: Theme.text
                    selectionColor: Theme.lime
                    selectedTextColor: Theme.pine
                    font.pixelSize: text.length <= 260 ? 32 : text.length <= 700 ? 23 : 18
                    font.weight: text.length <= 260 ? Font.Medium : Font.Normal
                    font.letterSpacing: text.length <= 260 ? -0.5 : 0
                    Accessible.name: qsTr("Answer")
                }
                Item { width: 1; height: 36 }
                Face { text: qsTr("What the model had"); font.pixelSize: 16; font.weight: Font.Bold; bottomPadding: 10 }
                Repeater { model: answer.s.review?.parts ?? []; PartRow { required property var modelData; wide: true; width: 430; icon: modelData.rule ? "rule" : "file"; title: modelData.name; note: modelData.place } }
            }
        }
        Column {
            id: buttons
            anchors { left: parent.left; leftMargin: answer.shell.edge; bottom: parent.bottom; bottomMargin: 34 }
            spacing: 14
            Row {
                spacing: 12
                Pill { objectName: "again"; focus: true; strong: true; text: qsTr("Ask something else"); onClicked: answer.shell.link.send({ "do": "go", "to": "ask" }) }
                Pill { objectName: "copy"; text: answer.copied ? qsTr("Copied") : qsTr("Copy answer"); onClicked: { answer.shell.link.copy(answer.s.answer); answer.copied = true } }
            }
            Face { objectName: "answer-note"; text: answer.s.message || qsTr("Closing the window discards this answer."); color: answer.s.message ? Theme.text : Theme.soft; font.weight: answer.s.message ? Font.Medium : Font.Normal }
        }
    }
}
