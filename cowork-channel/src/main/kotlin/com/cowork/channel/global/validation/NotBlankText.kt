package com.cowork.channel.global.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import kotlin.reflect.KClass

/**
 * 공백 이외의 문자가 하나 이상 있는 문자열만 허용한다. 공백은 Kotlin `isBlank()`의 기준을 따른다.
 * `null`은 검사하지 않으므로 부분 수정 요청에서 생략한 필드에도 사용할 수 있다.
 * OpenAPI 스키마에 `pattern`을 만들지 않는다.
 */
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [NotBlankTextValidator::class])
annotation class NotBlankText(
    val message: String = "공백일 수 없습니다.",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class NotBlankTextValidator : ConstraintValidator<NotBlankText, CharSequence> {
    override fun isValid(value: CharSequence?, context: ConstraintValidatorContext): Boolean =
        value == null || value.isNotBlank()
}
