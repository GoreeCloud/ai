import QtQuick

// A question that must be answered first. "No" is chosen to begin with.
FocusScope {
    id: box
    property string title
    property string note
    property string yes
    property string no
    property var then: null
    visible: false
    anchors.fill: parent
    z: 10
    function ask(options) {
        title = options.title; note = options.note; yes = options.yes; no = options.no; then = options.then
        visible = true
        stay.forceActiveFocus()
    }
    function end(sure) {
        const next = then
        visible = false
        then = null
        if (sure && next)
            next()
    }
    Accessible.role: Accessible.AlertMessage
    Accessible.name: title + " " + note
    Keys.onEscapePressed: end(false)
    Rectangle {
        anchors.fill: parent
        color: "#99051A11"
        topRightRadius: box.parent.corner ?? 0
        bottomRightRadius: box.parent.corner ?? 0
        topLeftRadius: box.parent.corner ?? 0
        bottomLeftRadius: box.parent.corner ?? 0
        MouseArea { anchors.fill: parent; hoverEnabled: true; acceptedButtons: Qt.AllButtons; onWheel: wheel => wheel.accepted = true }
    }
    Rectangle {
        anchors.centerIn: parent
        width: Math.min(520, parent.width - 80)
        height: words.implicitHeight + 64
        radius: 28
        color: Theme.canvas
        Column {
            id: words
            x: 32
            y: 32
            width: parent.width - 64
            spacing: 10
            Face { width: parent.width; text: box.title; font.pixelSize: 26; font.weight: Font.Bold }
            Face { width: parent.width; text: box.note; font.pixelSize: 17; color: Theme.soft }
            Item { width: 1; height: 12 }
            Row {
                spacing: 12
                Pill { id: stay; objectName: "message-no"; text: box.no; strong: true; onClicked: box.end(false); KeyNavigation.tab: go; KeyNavigation.backtab: go }
                Pill { id: go; objectName: "message-yes"; text: box.yes; onClicked: box.end(true); KeyNavigation.tab: stay; KeyNavigation.backtab: stay }
            }
        }
    }
}
