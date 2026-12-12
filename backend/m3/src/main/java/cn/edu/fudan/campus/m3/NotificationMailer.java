package cn.edu.fudan.campus.m3;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class NotificationMailer {
  private final NotificationCenter center;
  private final JavaMailSender sender;
  private final String from;

  public NotificationMailer(NotificationCenter center, JavaMailSender sender,
      @Value("${campus.mail-from:noreply@campus.test}") String from) {
    this.center = center;
    this.sender = sender;
    this.from = from;
  }

  @Scheduled(fixedDelay = 3000)
  public void deliver() {
    for (String id : center.pending()) center.claim(id).ifPresent(this::send);
  }

  private void send(NotificationCenter.Delivery delivery) {
    var message = new SimpleMailMessage();
    message.setFrom(from);
    message.setTo(delivery.email());
    message.setSubject("校园资源平台通知");
    message.setText(delivery.message());
    try {
      sender.send(message);
    } catch (org.springframework.mail.MailException e) {
      // Persist a safe error code only. SMTP diagnostics may contain recipient information.
      center.finish(delivery, false);
      return;
    }
    center.finish(delivery, true);
  }
}
