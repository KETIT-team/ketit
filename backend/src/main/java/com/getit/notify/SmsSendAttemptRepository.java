package com.getit.notify;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SmsSendAttemptRepository extends JpaRepository<SmsSendAttempt, String> {
}
