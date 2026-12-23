package io.orangebeard.client.support;

import org.junitpioneer.jupiter.ClearEnvironmentVariable;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The pipelines set these variables for the Orangebeard listener. Tests must not see them: they would change the
 * configuration under test, and add the runs that the tests make up to the real run info file.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ClearEnvironmentVariable(key = "orangebeard_endpoint")
@ClearEnvironmentVariable(key = "orangebeard_token")
@ClearEnvironmentVariable(key = "orangebeard_project")
@ClearEnvironmentVariable(key = "orangebeard_testset")
@ClearEnvironmentVariable(key = "orangebeard_description")
@ClearEnvironmentVariable(key = "orangebeard_attributes")
@ClearEnvironmentVariable(key = "orangebeard_referenceUrl")
@ClearEnvironmentVariable(key = "ORANGEBEARD_RUN_INFO_FILE")
public @interface HideOrangebeardVariables {
}
