#pragma once
#include <QFont>
#include <QFontDatabase>
#include <QGuiApplication>

// Roboto, as in the approved drawings and the Android app, where it is installed.
inline void useFont() {
    if (QFontDatabase::hasFamily(QStringLiteral("Roboto")))
        QGuiApplication::setFont(QFont(QStringLiteral("Roboto")));
}
