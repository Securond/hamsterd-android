#ifndef CONTROLLER_H
#define CONTROLLER_H

#define SERVICE_VERSION                 "1.0.2"
#define PUSH_AGENT_VERSION              "1.2"
#define PUSH_HEARTBEAT_INTERVAL         30000
#define PUSH_HTTP_TIMEOUT               15
#define PUSH_HTTP_ATTEMPTS              3
#define IMAGE_MAX_BYTES                 (1024 * 1024)

#include <functional>
#include <QProcess>
#include <QTemporaryFile>
#include "homed.h"

class Controller : public HOMEd
{
    Q_OBJECT

public:

    Controller(const QString &configFile);

private:

    QString m_apiBase, m_installId, m_key, m_caFile, m_curl;
    QString m_topicRegister, m_topicNotify, m_topicAgent, m_topicLastRegister, m_topicPing;
    QTimer *m_heartbeatTimer;

    void httpPost(const QString &path, const QJsonObject &body, const std::function <void (int, const QString &)> &callback, int attempt = 0);
    void httpSend(const QString &path, const QByteArray &payload, const QString &contentType, const std::function <void (int, const QString &)> &callback, int attempt = 0);
    void sendNotify(const QJsonObject &payload);
    void publishAgentStatus(bool online = true);
    void publishLastRegister(const QString &device);
    void handleRegister(const QJsonObject &json);
    void handleNotify(const QJsonObject &json);

public slots:

    void quit(void) override;

private slots:

    void mqttConnected(void) override;
    void mqttReceived(const QByteArray &message, const QMqttTopicName &topic) override;

    void heartbeat(void);

};

#endif
