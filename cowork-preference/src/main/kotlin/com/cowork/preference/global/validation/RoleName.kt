package com.cowork.preference.global.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import kotlin.reflect.KClass

@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [RoleNameValidator::class])
annotation class RoleName(
    val message: String = "Invalid roleName",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class RoleNameValidator : ConstraintValidator<RoleName, String> {
    override fun isValid(value: String?, context: ConstraintValidatorContext): Boolean =
        !value.isNullOrBlank() && value.length <= 50
}
