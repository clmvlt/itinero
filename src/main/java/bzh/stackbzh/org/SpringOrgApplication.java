package bzh.stackbzh.org;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class SpringOrgApplication {

    public static void main(String[] args) {
        SpringApplication.run(SpringOrgApplication.class, args);
    }
}
