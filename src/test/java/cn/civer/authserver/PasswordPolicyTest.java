package cn.civer.authserver.service;

import cn.civer.authserver.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordPolicyTest {

	@Test
	@DisplayName("合法密码（8 位至 72 字节）通过校验")
	void validPasswordsPass() {
		assertThatCode(() -> PasswordPolicy.requireValid("12345678")).doesNotThrowAnyException();
		assertThatCode(() -> PasswordPolicy.requireValid("a".repeat(72))).doesNotThrowAnyException();
		assertThatCode(() -> PasswordPolicy.requireValid("强密码Abc!12")).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("空值或少于 8 位被拒绝")
	void blankOrTooShortRejected() {
		assertThatThrownBy(() -> PasswordPolicy.requireValid(null))
				.isInstanceOf(BusinessException.class)
				.hasMessageContaining("8");
		assertThatThrownBy(() -> PasswordPolicy.requireValid("        "))
				.isInstanceOf(BusinessException.class);
		assertThatThrownBy(() -> PasswordPolicy.requireValid("1234567"))
				.isInstanceOf(BusinessException.class)
				.hasMessageContaining("8");
	}

	@Test
	@DisplayName("超过 72 UTF-8 字节被拒绝（防止 BCrypt 静默截断）")
	void over72BytesRejected() {
		assertThatThrownBy(() -> PasswordPolicy.requireValid("a".repeat(73)))
				.isInstanceOf(BusinessException.class)
				.hasMessageContaining("72");
		// 25 个汉字 = 75 UTF-8 字节
		assertThatThrownBy(() -> PasswordPolicy.requireValid("密".repeat(25)))
				.isInstanceOf(BusinessException.class)
				.hasMessageContaining("72");
	}
}
