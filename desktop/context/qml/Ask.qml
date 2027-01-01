import QtQuick
import QtQuick.Controls.Basic

FocusScope {
    id: ask
    required property var shell
    readonly property var s: shell.s
    readonly property bool on: s.context?.on ?? false
    function find() { if (on && entry.text.trim().length > 0) shell.link.send({ "do": "find", "question": entry.text }) }
    Rectangle { anchors.fill: parent; color: Theme.canvas; topRightRadius: ask.shell.corner; bottomRightRadius: ask.shell.corner }
    Rectangle {
        id: field
        width: parent.width
        readonly property real normal: Math.min(450, parent.height * 0.6)
        // A long message makes it taller, so that the question stays in sight.
        height: Math.max(normal, note.y + note.height + scroll.anchors.topMargin + 44 + scroll.anchors.bottomMargin + line.height + line.anchors.bottomMargin + buttons.height + buttons.anchors.bottomMargin)
        color: Theme.field
        topRightRadius: ask.shell.corner
        clip: true
        Art { x: parent.width - 440; y: -30; width: 560 }
        Face { id: title; x: ask.shell.edge; y: Math.min(78, field.normal * 0.17); text: qsTr("What do you want to know?"); color: Theme.fieldText; font.pixelSize: 44; font.weight: Font.Bold; font.letterSpacing: -1; lineHeight: 1 }
        Face {
            id: note
            objectName: "ask-note"
            anchors { left: title.left; right: parent.right; rightMargin: ask.shell.edge; top: title.bottom; topMargin: 10 }
            text: ask.s.message || (ask.on ? qsTr("Context looks in the files you approved. You see every word before the model does.") : qsTr("Turn Context on to ask with your files."))
            color: ask.s.message ? Theme.lime : Theme.fieldSoft
            font.pixelSize: 17
            font.weight: ask.s.message ? Font.Medium : Font.Normal
            Accessible.role: ask.s.message ? Accessible.AlertMessage : Accessible.StaticText
            Accessible.name: text
        }
        ScrollView {
            id: scroll
            objectName: "question-room"
            focus: true
            anchors { left: title.left; right: note.right; top: note.bottom; topMargin: 22; bottom: line.top; bottomMargin: 10 }
            ScrollBar.horizontal.policy: ScrollBar.AlwaysOff
            TextArea {
                id: entry
                objectName: "question"
                focus: true
                padding: 0
                leftPadding: 0
                rightPadding: 14
                text: ask.shell.question
                onTextChanged: ask.shell.question = text
                textFormat: TextEdit.PlainText
                wrapMode: TextArea.Wrap
                color: Theme.fieldText
                selectionColor: Theme.lime
                selectedTextColor: Theme.pine
                placeholderText: qsTr("Ask in your own words")
                placeholderTextColor: Theme.fieldSoft
                font.pixelSize: 28
                background: null
                KeyNavigation.tab: find
                KeyNavigation.priority: KeyNavigation.BeforeItem
                Accessible.name: qsTr("Your question")
                Keys.onPressed: event => {
                    if ((event.key === Qt.Key_Return || event.key === Qt.Key_Enter) && (event.modifiers & Qt.ControlModifier)) {
                        ask.find()
                        event.accepted = true
                    }
                }
            }
        }
        Rectangle { id: line; anchors { left: title.left; right: note.right; bottom: buttons.top; bottomMargin: 24 } height: 2; color: Theme.lime; opacity: entry.activeFocus ? 1 : 0.55 }
        Row {
            id: buttons
            anchors { left: title.left; bottom: parent.bottom; bottomMargin: 40 }
            spacing: 18
            Pill { id: find; objectName: "find"; text: qsTr("Find in my files"); drawing: "search"; back: Theme.lime; front: Theme.pine; ring: "#FFFFFF"; enabled: ask.on && entry.text.trim().length > 0; onClicked: ask.find(); KeyNavigation.backtab: entry }
            Face { text: qsTr("%1, on this computer").arg(ask.s.profile?.model ?? ""); color: Theme.fieldSoft; anchors.verticalCenter: parent.verticalCenter }
        }
    }
    Item {
        anchors { left: parent.left; right: parent.right; top: field.bottom; bottom: parent.bottom; leftMargin: ask.shell.edge; rightMargin: ask.shell.edge; topMargin: 26 }
        clip: true
        Face { text: qsTr("Sent before"); font.pixelSize: 18; font.weight: Font.Bold }
        AbstractButton {
            id: all
            anchors { right: parent.right; top: parent.top; topMargin: -10 }
            visible: ask.s.rows?.length > 0
            implicitHeight: 44
            implicitWidth: 60
            Accessible.name: qsTr("See all that was sent before")
            Keys.onReturnPressed: click()
            onClicked: ask.shell.link.send({ "do": "go", "to": "record" })
            contentItem: Face { text: qsTr("See all"); color: Theme.action; font.weight: Font.DemiBold; horizontalAlignment: Text.AlignRight; verticalAlignment: Text.AlignVCenter; font.underline: all.visualFocus || all.hovered }
        }
        Column {
            y: 34
            width: parent.width
            Repeater { model: ask.s.rows ?? []; RecordRow { width: parent.width } }
            Face { visible: (ask.s.rows?.length ?? 0) === 0; topPadding: 6; text: qsTr("Nothing yet. Each question leaves a line here, without its words."); color: Theme.soft }
        }
    }
}
