# From GoreeCloud UI

Exact copies from [GoreeCloud/gc-ui](https://github.com/GoreeCloud/gc-ui/tree/2f45bb651260663160b298d65dec068eb4e42514/native/window-framework/qt), commit `2f45bb6`, under its MIT license: the round window buttons, and the bridge that asks the desktop to move or resize the window. Do not edit them here; the hosted check compares them with `SHA256SUMS`.

The full window of that framework puts a title bar above the content. The approved drawings let the content reach the top edge, so `qml/Main.qml` holds its own frame with the same buttons, names and order.
