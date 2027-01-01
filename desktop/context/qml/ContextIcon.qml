import QtQuick
import QtQuick.Shapes

// Exact shapes and colors of the approved Context icon.
Item {
    id: icon
    width: 34
    height: width
    Accessible.ignored: true
    Shape {
        width: 128
        height: 128
        scale: icon.width / 128
        transformOrigin: Item.TopLeft
        preferredRendererType: Shape.CurveRenderer
        ShapePath { strokeWidth: -1; fillColor: "#7A1F4B"; PathSvg { path: "M34 4h60a30 30 0 0 1 30 30v60a30 30 0 0 1-30 30H34a30 30 0 0 1-30-30V34a30 30 0 0 1 30-30Z" } }
        ShapePath { strokeWidth: -1; fillColor: "#FFFFFF"; PathSvg { path: "M37 20h37l24 24v55a7 7 0 0 1-7 7H37a7 7 0 0 1-7-7V27a7 7 0 0 1 7-7Z" } }
        ShapePath { strokeWidth: -1; fillColor: "#E9B3CB"; PathSvg { path: "M74 20l24 24H81a7 7 0 0 1-7-7Z" } }
        ShapePath { strokeWidth: 7; strokeColor: "#7A1F4B"; fillColor: "transparent"; capStyle: ShapePath.RoundCap; PathSvg { path: "M43 38h17" } }
        ShapePath { strokeWidth: 6; strokeColor: "#7A1F4B"; fillColor: "#FFB238"; joinStyle: ShapePath.RoundJoin; PathSvg { path: "M62 62H75a7.5 7.5 0 1 1 10 0H98V99a7 7 0 0 1-7 7H62V90a7.5 7.5 0 1 1 0-10Z" } }
    }
}
