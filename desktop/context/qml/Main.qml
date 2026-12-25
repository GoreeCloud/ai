import QtQuick
import QtQuick.Controls.Basic

Window {
    id: shell
    required property var link
    required property var geometry
    readonly property var s: link.state
    // The question stays here, so no screen can lose it.
    property string question
    property bool over: false
    property bool systemFrame: false
    readonly property bool contrast: Application.styleHints.accessibility.contrastPreference === Qt.HighContrast
    readonly property bool calm: Application.styleHints.accessibility.motionPreference === Qt.ReducedMotion
    readonly property bool ownFrame: geometry.ready && !contrast && !systemFrame
    readonly property real corner: ownFrame && visibility === Window.Windowed ? 28 : 0
    readonly property bool darkBehindButtons: Theme.dark || s.screen === "answering" || s.screen === "finding" || s.screen === "connect" || (s.screen === "ask" && !!s.context?.connected)
    readonly property bool tight: width < 1060
    readonly property int edge: tight ? 36 : 56
    width: 1180
    height: 760
    minimumWidth: 960
    minimumHeight: 680
    title: qsTr("Ask with Context")
    flags: ownFrame ? Qt.Window | Qt.FramelessWindowHint : Qt.Window
    color: ownFrame ? "transparent" : Theme.canvas

    Binding { target: Theme; property: "dark"; value: shell.s.look === "dark" || (shell.s.look !== "light" && Application.styleHints.colorScheme === Qt.Dark) }
    Connections {
        target: shell.link
        function onStateChanged() {
            if (shell.s.fresh)
                shell.question = ""
        }
    }
    onClosing: event => {
        if (!over && s.screen === "answering") {
            event.accepted = false
            message.ask({ title: qsTr("Close now?"), note: qsTr("The model already has the files. If you close now, you will not see its answer."), yes: qsTr("Close"), no: qsTr("Keep waiting"), then: () => { shell.over = true; shell.close() } })
        }
    }

    Item {
        id: frame
        anchors.fill: parent
        readonly property real corner: shell.corner
        Rail { id: rail; shell: shell; width: shell.tight ? 212 : 232; height: parent.height }
        Loader {
            id: screen
            objectName: "screen"
            focus: true
            anchors { left: rail.right; right: parent.right; top: parent.top; bottom: parent.bottom }
            readonly property string page: ({ ask: "Ask.qml", connect: "Connect.qml", finding: "Waiting.qml", review: "Review.qml", nothing: "Nothing.qml", answering: "Waiting.qml", answer: "Answer.qml", record: "Record.qml", connection: "Connection.qml", settings: "Settings.qml" }[shell.s.screen] ?? "")
            onPageChanged: {
                message.end(false)
                setSource(page, { shell: shell })
                if (item)
                    item.forceActiveFocus()
            }
        }
        // Moving the window by its top edge, as with any other window.
        Item {
            visible: shell.ownFrame
            x: rail.width
            width: parent.width - rail.width - 156
            height: 40
            z: 2
            TapHandler { gesturePolicy: TapHandler.DragThreshold; onDoubleTapped: shell.toggle() }
            DragHandler { target: null; enabled: shell.visibility === Window.Windowed; onActiveChanged: if (active) shell.geometry.beginMove() }
        }
        Item {
            visible: shell.ownFrame
            width: rail.width
            height: 80
            DragHandler { target: null; enabled: shell.visibility === Window.Windowed; onActiveChanged: if (active) shell.geometry.beginMove() }
        }
        Row {
            objectName: "window-buttons"
            visible: shell.ownFrame
            anchors { right: parent.right; rightMargin: 12; top: parent.top; topMargin: 10 }
            z: 3
            LayoutMirroring.enabled: false
            readonly property var faces: shell.darkBehindButtons ? Theme.nodesOnDark : Theme.nodes
            readonly property color ring: shell.darkBehindButtons ? "#FFFFFF" : Theme.text
            CommandNode { objectName: "gwfDismiss"; actionName: qsTr("Close window"); faceColor: parent.faces[0]; focusColor: parent.ring; faceSize: 18; targetSize: 44; onClicked: shell.close() }
            CommandNode { objectName: "gwfDock"; actionName: qsTr("Minimize window"); faceColor: parent.faces[1]; focusColor: parent.ring; faceSize: 18; targetSize: 44; onClicked: shell.showMinimized() }
            CommandNode { objectName: "gwfExpand"; actionName: shell.visibility === Window.Maximized ? qsTr("Restore window") : qsTr("Maximize window"); faceColor: parent.faces[2]; focusColor: parent.ring; faceSize: 18; targetSize: 44; onClicked: shell.toggle() }
        }
        Message { id: message; objectName: "message" }
    }
    readonly property alias message: message
    function toggle() { visibility === Window.Maximized ? showNormal() : showMaximized() }

    Repeater {
        model: shell.ownFrame ? [[Qt.LeftEdge | Qt.TopEdge, 0, 0, Qt.SizeFDiagCursor], [Qt.RightEdge | Qt.TopEdge, 2, 0, Qt.SizeBDiagCursor], [Qt.LeftEdge | Qt.BottomEdge, 0, 2, Qt.SizeBDiagCursor], [Qt.RightEdge | Qt.BottomEdge, 2, 2, Qt.SizeFDiagCursor],
            [Qt.TopEdge, 1, 0, Qt.SizeVerCursor], [Qt.BottomEdge, 1, 2, Qt.SizeVerCursor], [Qt.LeftEdge, 0, 1, Qt.SizeHorCursor], [Qt.RightEdge, 2, 1, Qt.SizeHorCursor]] : []
        MouseArea {
            required property var modelData
            readonly property int grip: 7
            enabled: shell.visibility === Window.Windowed
            visible: enabled
            x: [0, grip, shell.width - grip][modelData[1]]
            y: [0, grip, shell.height - grip][modelData[2]]
            width: modelData[1] === 1 ? shell.width - 2 * grip : grip
            height: modelData[2] === 1 ? shell.height - 2 * grip : grip
            cursorShape: modelData[3]
            onPressed: shell.geometry.beginResize(modelData[0])
        }
    }
}
