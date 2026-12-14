package com.evenu.evenu_server.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "users")
public class User {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 10)
	private String nickname;

	@Column(length = 254)
	private String email;

	private String passwordHash;

	@Column(name = "kakao_user_id")
	private Long kakaoUserId;

	@Column(nullable = false)
	private boolean termsAgreed;

	@Column(nullable = false)
	private boolean privacyAgreed;

	@Column(nullable = false)
	private boolean locationAgreed;

	@Column(nullable = false)
	private long sessionVersion;

	public long getSessionVersion() {
		return sessionVersion;
	}

	protected User() {
	}

	public User(String nickname, String email, String passwordHash, boolean termsAgreed,
			boolean privacyAgreed, boolean locationAgreed) {
		this.nickname = nickname;
		this.email = email;
		this.passwordHash = passwordHash;
		this.termsAgreed = termsAgreed;
		this.privacyAgreed = privacyAgreed;
		this.locationAgreed = locationAgreed;
	}

	public static User kakao(long kakaoId, String nickname, boolean terms, boolean privacy, boolean location) {
		var user = new User(nickname, null, null, terms, privacy, location);
		user.kakaoUserId = kakaoId;
		return user;
	}

	public Long getId() {
		return id;
	}

	public String getNickname() {
		return nickname;
	}

	public String getEmail() {
		return email;
	}

	public String getPasswordHash() {
		return passwordHash;
	}

}
