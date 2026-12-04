package com.sebu.backend.labchat;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import java.util.*;
import static com.sebu.backend.labchat.LabChatModels.Source;

@Repository
@Profile("ai-local")
class LabCatalog {
    record Lab(long id, String name, String professor, String department, String description, List<String> fields) {
        String topic() { return String.join(", ",fields)+" "+description; }
        String searchText() { return name+" "+professor+" "+department+" "+topic(); }
        List<Source> sources() {
            List<Source> result = new ArrayList<>();
            if (!fields.isEmpty()) result.add(new Source(id+"-f","RESEARCH_FIELD",id,String.join(", ",fields)));
            if (!description.isBlank()) result.add(new Source(id+"-d","LAB_DESCRIPTION",id,description));
            result.add(new Source(id+"-i","LAB_PROFILE",id,name+" · "+professor+" 교수 · "+department));
            return result;
        }
    }
    private final JdbcClient jdbc;
    LabCatalog(JdbcClient jdbc) { this.jdbc=jdbc; }

    Map<Long,Lab> current() {
        return jdbc.sql("""
                SELECT l.id,l.name,p.name professor,d.name department,COALESCE(l.description,'') description,
                       rf.name field_name
                FROM laboratory l JOIN professor p ON p.id=l.professor_id JOIN department d ON d.id=l.department_id
                LEFT JOIN laboratory_research_field lf ON lf.laboratory_id=l.id
                LEFT JOIN research_field rf ON rf.id=lf.research_field_id
                WHERE l.deleted_at IS NULL ORDER BY l.id,rf.id
                """).query(rows -> {
            Map<Long,Lab> labs=new LinkedHashMap<>();
            while (rows.next()) {
                long id=rows.getLong("id");
                Lab lab=labs.get(id);
                if (lab==null) {
                    lab=new Lab(id,rows.getString("name"),rows.getString("professor"),rows.getString("department"),
                            rows.getString("description"),new ArrayList<>());
                    labs.put(id,lab);
                }
                String field=rows.getString("field_name");
                if (field!=null) lab.fields.add(field);
            }
            return labs;
        });
    }

    List<Source> article(long articleId,long labId, boolean preview) {
        return jdbc.sql("""
                SELECT af.research_field_id, rf.name, af.reason, a.original_title
                FROM news_article a JOIN news_article_research_field af ON af.article_id=a.id
                JOIN laboratory_research_field lf ON lf.research_field_id=af.research_field_id
                JOIN research_field rf ON rf.id=af.research_field_id
                WHERE a.id=:article AND a.status='READY' AND (a.preview=FALSE OR :preview=TRUE)
                AND lf.laboratory_id=:lab ORDER BY af.position_no
                """).param("article",articleId).param("lab",labId).param("preview",preview).query((r,i)->
                new Source("a"+articleId+"-"+labId+"-"+r.getLong(1),"ARTICLE_FIELD",labId,
                        r.getString(4)+" · "+r.getString(2)+" · "+r.getString(3))).list();
    }
}
