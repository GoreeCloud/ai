#pragma once
#include <QObject>
#include <QSocketNotifier>
#include <QVariantMap>

// Carries JSON lines between the window and GoreeCloud AI. It decides nothing:
// the state comes in, and what the person chose goes out.
class Link final : public QObject {
    Q_OBJECT
    Q_PROPERTY(QVariantMap state READ state NOTIFY stateChanged)
public:
    Link(int in, int out, QObject *parent = nullptr);
    QVariantMap state() const { return m_state; }
    void set(const QVariantMap &state);
    Q_INVOKABLE void send(const QVariantMap &message);
    Q_INVOKABLE void copy(const QString &text);
    Q_INVOKABLE QString system() const;
signals:
    void stateChanged();
    void sent(const QVariantMap &message);
    void ended();
private:
    void read();
    int m_in, m_out;
    QSocketNotifier m_ready;
    QByteArray m_buffer;
    QVariantMap m_state;
};
