package com.evenu.evenu_server.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.util.UriComponentsBuilder;

@Component
class PasswordResetMailer {

	private static final Logger LOGGER = LoggerFactory.getLogger(PasswordResetMailer.class);
	private final JavaMailSender mailSender;
	private final String from;
	private final String frontendUrl;

	PasswordResetMailer(JavaMailSender mailSender, @Value("${evenu.password-reset.from}") String from,
			@Value("${evenu.password-reset.frontend-url}") String frontendUrl) {
		this.mailSender = mailSender;
		this.from = from;
		this.frontendUrl = frontendUrl;
	}

	@Async
	@TransactionalEventListener
	public void send(PasswordResetService.ResetMail reset) {
		String link = UriComponentsBuilder.fromUriString(frontendUrl).queryParam("token", reset.token())
				.build().toUriString();
		SimpleMailMessage message = new SimpleMailMessage();
		message.setFrom(from);
		message.setTo(reset.email());
		message.setSubject("EvenU 비밀번호 재설정");
		message.setText("다음 링크에서 비밀번호를 재설정할 수 있습니다.\n" + link);
		try {
			mailSender.send(message);
		} catch (MailException exception) {
			LOGGER.warn("Password reset mail delivery failed ({})", exception.getClass().getSimpleName());
		}
	}
}
