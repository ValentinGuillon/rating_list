#!/usr/bin/env python3
"""Regenerate the synthetic manual test profile for the CURRENT profile format.

This is development tooling only. The output lives in instrumentation assets,
never the production APK, and contains no personal data. IDs are deterministic.
Run from any directory with Python 3; no third-party packages are needed.
"""
import json,uuid
from pathlib import Path
NS=uuid.UUID('60dfb207-1161-4727-a908-806055c23fd7')
def uid(key):return str(uuid.uuid5(NS,key))
collections=[]
class Fixture:
    def __init__(self,key,name,fields,*,archived=False,secondary=None,sort=None,descending=None,choice_filter=None):
        self.key=key; self.fields={}; self.options={}
        # field tuple: (key, label, type, sortable, archived, choice labels)
        opts=[]
        for pos,(fk,label,t,sortable,archive,ratings) in enumerate(fields):
            id=uid(f'{key}/field/{fk}'); self.fields[fk]={'id':id,'name':label,'type':t,'position':pos,'sortable':sortable,'primary':pos==0,'archived':archive}
            assert pos!=0 or sortable and not archive
            assert bool(ratings)==(t=='CHOICE')
            for i,r in enumerate(ratings):
                o={'id':uid(f'{key}/field/{fk}/option/{i}'),'fieldId':id,'label':r,'position':i};opts.append(o);self.options[fk,r]=o['id']
        primary=fields[0][0]; sort=sort or primary
        self.data={'id':uid(f'{key}/collection'),'name':name,'archived':archived,'creationOrder':len(collections)+1,
            'sortFieldId':self.fields[sort]['id'],'descending':self.fields[sort]['type'] in ['NUMBER','DATE','PERIOD','DURATION'] if descending is None else descending,
            'secondaryFieldId':self.fields[secondary]['id'] if secondary else None,'sortChoiceId':self.options[sort,choice_filter] if choice_filter is not None else None,'sortTagKeys':None,'sortStrategy':'DEFAULT','searchCriteria':None,
            'fields':list(self.fields.values()),'cards':[],'choiceOptions':opts,'values':[]}
        collections.append(self.data)
    def card(self,key,*,unknown_order=False,**kwargs):
        assert any(val is not None and val != '' for val in kwargs.values()), 'Empty card fixture'
        card={'id':uid(f'{self.key}/card/{key}'),'creationOrder':None if unknown_order else len(self.data['cards'])+1};self.data['cards'].append(card)
        for fk,val in kwargs.items():
            if val is None:continue
            f=self.fields[fk];t=f['type'];v=dict(cardId=card['id'],fieldId=f['id'],text=None,number=None,firstYear=None,latestYear=None,choiceOptionId=None)
            if t=='NUMBER': v['number']=val # ordered canonical decimal or integer fraction tokens separated by commas
            elif t=='CHOICE':v['choiceOptionId']=self.options[fk,val]
            elif t=='TAGS':v['text']='\n'.join(val)
            else:v['text']=val
            self.data['values'].append(v)

def f(key,label,t,sortable=True,archive=False,ratings=()):return key,label,t,sortable,archive,ratings
lab=Fixture('lab','Test lab',[
 f('title','Title','TEXT'),f('alt','Title','TEXT'),f('notes','Notes','LONG_TEXT'),f('review','Review','LONG_TEXT'),
 f('score','Score','NUMBER'),f('episodes','Episodes','NUMBER',False),f('release','Release','DATE'),f('dates','Other dates','DATE'),
 f('run','Run','PERIOD'),f('periods','Other periods','PERIOD'),f('rating','Rating','CHOICE',ratings=('S','A','B','C')),
 f('spare','Spare rating','CHOICE',ratings=('High','Medium','Low')),f('status','Status','CHOICE',ratings=('Canceled','Completed','Ongoing')),f('progress','Progress','CHOICE',ratings=('Canceled','Completed','Ongoing')),
 f('genres','Genres','TAGS'),f('actors','Actors','TAGS'),
 f('old_release','Release','DATE',archive=True),f('old_notes','Old notes','LONG_TEXT',archive=True),f('old_text','Old notes','TEXT',archive=True),
 f('runtime','Runtime','DURATION'),f('durations','Other durations','DURATION')
],secondary='notes')
lab.card('full',genres=['Drama','Science fiction'],actors=['Alex','Morgan'],title='Éclair',alt='Alternate title',notes='First line\nSecond line\nThird line',review='A detailed review with accents: été, Noël, résumé.',score='1234567890.0000000000000001,-2.5,0,-2.5,2/4,-1/3',episodes='12,24,12',release='2024-02-29,1998,2024-02-29',dates='2026-12-25,@1/2/29,@3/15/30,@4/30/15,2001-04,@3/15/30',run='2024-02-29:2025-03,1998:2001,2024-02-29:2025-03',periods='2020-12:2021-02',rating='S',status='Completed',progress='Ongoing',old_release='1998',old_notes='Preserved first note\nStill here.',old_text='Archived text')
lab.card('duplicate',genres=['Horror','Drama'],actors=['Morgan','Sam'],title='éclair',alt='Different content, same primary',notes='Duplicate title; independent card.',score='1234567890.0000000000000002',episodes='24',release='2024',dates='2024-02',run='2024:2024-02',rating='A',status='Ongoing',progress='Completed',old_release='2024-02',old_notes='Second preserved note')
lab.card('alpha',genres=['Comedy','Horror'],actors=['Alex'],title='Alpha',alt='Second text field',notes='A short note',review='Same score as another card.',score='-2.5',episodes='1',release='2000-01-01',dates='2000',run='2000:2000',periods='2024-03-01:2024-03-03',rating='C',status='Canceled',progress='Canceled',old_text='Keep this too')
lab.card('zebra',genres=['Comedy'],title='Zebra',review='Some values are missing.',rating='B')
lab.card('missing_title',alt='Unknown title',notes='No primary value, but other information exists.',score='-2.5',release='2026-01',run='2025-12:2026-01',rating='A',status='Ongoing',old_notes='Archived without a title')
lab.card('empty',old_notes='Only archived data remains. Confirm keeping or deleting this card.')
lab.card('zero',title='Beta',alt='Zero is not empty',notes='Zero versus a missing number',score='0',episodes='0',release='2024-02',dates='2024,2024-02,2024-02-29',run='2024-02:2024-02-29',rating='C',status='Completed',progress='Completed')
lab.card('accent',genres=['Café, Paris','Science fiction'],actors=['Élodie'],title='Résumé',review='Accent-insensitive search: resume.',score='1E+3',release='2026-12-25',periods='2010:2011,2020-03:2020-04',rating='S',progress='Ongoing')
lab.card('wrap',title='Long text and wrapping',notes='This intentionally long note should wrap without clipping. '*9+'\nA second paragraph.\n\nLast line.',review='This review contains a very long line and a line break. '*5+'\nEnd of review.',score='3.125',episodes='3',release='2010',status='Ongoing')

number=Fixture('number','Test lab',[f('p','Number','NUMBER'),f('note','Description','TEXT'),f('rating','Extra rating','CHOICE',ratings=('High','Medium','Low'))],secondary='note')
for i,(value,label,rate) in enumerate([('1234567890.0000000000000001,3,-2.5,3','Ordered numbers with a repeated value','High'),('1234567890.0000000000000002','Slightly higher decimal','Low'),('0','Zero','Medium'),('-5.25','Negative','High'),('0','Duplicate zero','Low'),(None,'Missing primary','Medium')]):number.card(str(i),p=value,note=label,rating=rate)
number.card('empty',note='Only this field is filled; clear it to test card deletion.')
number.card('third',p='1/3',note='Exact third; cannot be represented by a finite decimal',rating='High')
number.card('half',p='1/2',note='Half as a fraction',rating='Medium')
number.card('unreduced',p='2/4',note='Unreduced half; preserve this representation',rating='Low')
number.card('decimal-half',p='0.5',note='Half as a decimal; same numerical value',rating='High')
notepad=Fixture('notepad','Notepad primary',[f('p','Note','LONG_TEXT'),f('note','Description','TEXT')],secondary='note')
long='A long line intended to wrap when this Notepad is Primary. '*8+'\nSecond line\nLast line.'
for i,(value,label) in enumerate([('One line','Single line'),('Two lines\nWith accents: café','Multiple lines'),('Two lines\nWith accents: café','Duplicate'),(long,'Long note'),(None,'Missing primary')]):notepad.card(str(i),p=value,note=label)
notepad.card('empty',note='Only this field is filled; clear it to test card deletion.')
date=Fixture('date','Date primary',[f('p','Dates','DATE'),f('note','Description','TEXT')],secondary='note')
for i,(value,label) in enumerate([('2024','Year only'),('2024-02','Month and year'),('2024-02-29','Leap day'),('2026-12,1999,2024-02-29,1999','Ordered dates with a repeated year'),('2024-02-29','Duplicate leap day'),(None,'Missing primary')]):date.card(str(i),p=value,note=label)
date.card('empty',note='Only this field is filled; clear it to test card deletion.')
date.card('full-time',p='@0/2026/12/24/15/30/45',note='Full date and time')
date.card('yearless-leap',p='@1/2/29',note='February 29 without a year')
date.card('day-hour',p='@2/24/15',note='Day 24, hour 15; no month or year')
date.card('midnight',p='@3/0/0',note='Midnight in 12-hour and 24-hour time')
date.card('minute-second',p='@4/30/15',note='Minute and second, no hour')
date.card('second-zero',p='@5/0',note='Zero seconds is not absence')
date.card('prehistoric',p='@0/-64999999',note='65,000,000 BC; arbitrary precision')
date.card('last-bc',p='@0/0/2/29',note='1 BC leap day (astronomical year zero)')
date.card('first-ad',p='1',note='1 AD follows 1 BC; no displayed year zero')
date.card('far-future',p='@0/1000000000000000000000000000000000000000',note='Arbitrary-precision future year')
period=Fixture('period','Period primary',[f('p','Periods','PERIOD'),f('note','Description','TEXT')],secondary='note')
for i,(value,label) in enumerate([('1999:2002','Years'),('2024-02:2024-03','Months'),('2024-02-29:2024-03-01','Days'),('2025-12:2026-01,2000:2001,2025-12:2026-01','Ordered periods with a repeated range'),('2024-02:2024-03','Duplicate period'),(None,'Missing primary')]):period.card(str(i),p=value,note=label)
period.card('empty',note='Only this field is filled; clear it to test card deletion.')
# Redesign 9: calendar ambiguity, precision, wrapping, eras, and stable Present markers.
period.card('month-precision',p='@1/2:@1/3',note='February to March: one month, without a day equivalent.')
period.card('month-day-range',p='@1/2/1:@1/3',note='February 1 to March: 28 to 29 days.')
period.card('leap-range',p='@1/2/28:@1/3/1,@1/2/29:@1/3/1',note='One to two days, then exactly one day.')
period.card('monthless-range',p='@2/25:@2/5,@2/31:@2/1',note='8 to 11 days; exactly one day.')
period.card('clock-wrap',p='@3/23/0:@3/2/0,@4/50:@4/10,@5/59:@5/0',note='Midnight, hour and minute wrapping.')
period.card('era-boundary',p='@0/0/12/31/23/59/59:@0/1/1/1/0/0/0',note='One second across the BC/AD boundary.')
period.card('huge-years',p='@0/-64999999:@0/1000000000000000000000000000000000000000',note='Arbitrary-precision years.')
period.card('present',p='2000:PRESENT',note='Dynamic Present; no stored inferred end.')
period.card('zero',p='@3/15/30:@3/15/30/0',note='Different precisions, zero duration.')
period.card('clamped-month',p='2025-01-31:2025-02-28',note='One complete clamped calendar month.')
lab.card('period-components',title='Period component lab',run='@1/2/1:@1/3,@3/23/0:@3/2/0,2000:PRESENT',periods='@2/25:@2/5,2025-01-31:2025-02-28',notes='Mixed period precision, duration ranges, fixed and dynamic ends.')
rating=Fixture('rating','Choice primary - Rating',[f('p','Rating','CHOICE',ratings=('Excellent','Good','Fair','Poor')),f('note','Description','TEXT'),f('old_choice','Archived choice','CHOICE',archive=True,ratings=('Keep','Other'))],secondary='note')
for i,(value,label) in enumerate([('Excellent','Highest'),('Good','Second'),('Poor','Lowest'),('Good','Duplicate'),(None,'Missing primary')]):rating.card(str(i),p=value,note=label)
rating.card('empty',note='Only this field is filled; clear it to test card deletion.',old_choice='Keep')
rating.card('choice-only',p='Poor')
status=Fixture('status','Choice primary - Status',[f('p','Status','CHOICE',ratings=('Canceled','Completed','Ongoing')),f('note','Description','TEXT'),f('watched','Watched','CHOICE',ratings=('Yes',))],secondary='note')
for i,(value,label) in enumerate([('Completed','Finished'),('Ongoing','In progress'),('Canceled','Cancelled'),('Ongoing','Duplicate'),(None,'Missing primary')]):status.card(str(i),p=value,note=label,watched='Yes' if i==0 else None)
status.card('empty',note='Only this field is filled; clear it to test card deletion.')
status.card('choice-only',p='Ongoing')
tags=Fixture('tags','Tags primary',[f('p','Genres','TAGS'),f('note','Description','TEXT'),f('other','Actors','TAGS'),f('old_tags','Former tags','TAGS',archive=True)],secondary='note')
tags.card('0',p=['Horror','Drama'],note='First tag Horror; two values',other=['Alex','Morgan'],old_tags=['Archived label'])
tags.card('1',p=['Drama','Horror'],note='Same tag set in reverse order',other=['Morgan'])
tags.card('2',p=['Comedy','Science fiction','Com','com'],note='Both case variants; matches All (Com and com)',other=['Élodie'])
tags.card('3',p=['Café, Paris','One; two','A tag with a very long label that should wrap without losing text','com'],note='Punctuation and wrapping')
tags.card('4',p=['Unique'],note='Remove this card to remove Unique from suggestions')
tags.card('5',note='Missing primary, other field filled',other=['Alex'])
tags.card('6',p=['Horror','Com'],old_tags=['Archived label'])
archive=Fixture('archive','Test lab',[f('p','Title','TEXT'),f('note','Old notes','LONG_TEXT'),f('rate','Rating','CHOICE',ratings=('A','B'))],archived=True,secondary='note')
archive.card('0',p='Archived card',note='This entire collection is archived.',rate='A');archive.card('1',p='Archived card',note='Independent duplicate.',rate='B');archive.card('2',note='Archived collection, missing primary.')
Fixture('empty','Empty collection',[f('p','Title','TEXT')])
# Redesign 10: independent units, explicit zero, repeated values and exact comparison.
lab.card('duration-components',title='Duration component lab',runtime='::::135:',durations='2::3:::,1:0::::,::::90:,::::90:,:::::0',notes='Normalize individual entries using exact Gregorian averages.')
duration=Fixture('duration','Duration primary',[f('p','Durations','DURATION'),f('note','Description','TEXT')],secondary='note')
for key,value,label in [
    ('minutes','::::135:','135 minutes; normalize voluntarily'),
    ('hours',':::2:15:','2 hours, 15 minutes; same magnitude, different identity'),
    ('duplicate','::::135:','Exact duplicate of 135 minutes'),
    ('zero',':::::0','Explicit zero seconds'),
    ('zero-parts',':::0:0:','Explicit zero hours and minutes'),
    ('month',':1::::','One average Gregorian month'),
    ('thirty','::30:::','30 days, shorter than an average month'),
    ('thirty-one','::31:::','31 days, longer than an average month'),
    ('year','1:::::','One Gregorian average year'),
    ('months',':12::::','12 months, equal magnitude but distinct identity'),
    ('huge','1000000000000000000000000000000000000000:::::','Arbitrary-precision years'),
    ('repeated','::::90:,:::::15,::::90:','Repeated entries; sort by first saved duration'),
    ('gaps',':25:400:49:90:','Normalize across all six units using Gregorian averages'),
    ('missing',None,'Missing primary, other field filled'),
]:duration.card(key,p=value,note=label)
duration.card('duration-only',p=':::::1')
# Fictional records for deterministic multi-field browsing exercises. Actor names
# are search labels only, not claims about real film credits.
search=Fixture('advanced-search','Advanced search lab',[
 f('title','Title','TEXT'), f('rating','Rating','CHOICE',ratings=('S','A+','A','A-','B','C')),
 f('actors','Actors','TAGS',False), f('genre','Genre','TAGS'), f('release','Release','DATE'),
 f('filming','Filming','PERIOD'), f('runtime','Runtime','DURATION'), f('score','Score','NUMBER'),
 f('notes','Notes','LONG_TEXT',False)],secondary='rating')
search.card('coastal',title='Coastal Comedy',rating='S',actors=['Jim Carrey','Morgan Example'],genre=['Comedy','Adventure'],release='1994',filming='1993:1994',runtime='::::95:',score='0.5',notes='Café scene. Synthetic comedy.')
search.card('city',title='City Detective',rating='A+',actors=['Jim Carrey'],genre=['Crime','Comedy'],release='1998-06',filming='1997:1998',runtime=':::1:45:',score='1/2',notes='A detective in a café.')
search.card('snow',title='Snowbound Adventure',rating='B',actors=['Morgan Example'],genre=['Adventure','Comedy'],release='2001',filming='1999:2002',runtime=':::2::',score='2/4')
search.card('midnight',title='Midnight Mystery',rating='B',actors=['Jim Carrey'],genre=['Drama','Mystery'],release='2004-10',filming='2003:2004',runtime='::::130:',score='3/4')
search.card('summer',title='Summer Rehearsal',rating='A-',actors=['Jim Carrey'],genre=['Comedy'],release='2010-12-25,2012',filming='2009:2011',runtime='::::90:',score='3,0.5')
search.card('future',title='Future Laughs',rating='C',actors=['Jim Carrey'],genre=['Comedy'],release='2011',filming='2011:2012',runtime='::::89:',score='1/3')
search.card('early',title='Early Sketch',rating='S',actors=['Jim Carrey'],genre=['Comedy'],release='1989',filming='1988:1989',runtime='::::70:',score='2')
search.card('voyage',title='Long Voyage',rating='A',actors=['Morgan Example'],genre=['Drama','Adventure'],release='2007',filming='1990:2025',runtime=':::1:20:,:::3::',score='12,3,25')
search.card('missing-runtime',title='Missing Runtime',rating='B',actors=['Jim Carrey'],genre=['Comedy'],release='2005',filming='2004:2006')
search.card('unknown-release',title='Unknown Release',actors=['Jim Carrey'],genre=['Comedy'],runtime=':::2::',score='0.5')
search.card('winter',title='Winter Short',rating='A-',actors=['Morgan Example'],genre=['Drama'],release='@1/12/25',filming='@3/23/0:@3/2/0',runtime='::::30:',score='4')
search.card('undated',unknown_order=True,title='Undated Project',notes='First duplicate title control.')
search.card('undated-two',unknown_order=True,title='Undated Project',notes='Second duplicate title control.')
search.card('blank-primary',notes='Missing primary, still a valid card.')
for c in collections:
    c['cards'].sort(key=lambda x:x['id']);c['values'].sort(key=lambda x:(x['cardId'],x['fieldId']));c['choiceOptions'].sort(key=lambda x:(x['fieldId'],x['position'],x['id']))
profile={'format':'rating-list-profile','version':15,'preferences':{'language':'en','darkTheme':None,'use24HourClock':True},'collections':collections}
p=Path(__file__).resolve().parents[1] / 'app/src/androidTest/assets/rating-list-test-profile.json'
p.parent.mkdir(parents=True, exist_ok=True)
p.write_text(json.dumps(profile,ensure_ascii=False,indent=2)+'\n', encoding='utf-8')
print('collections',len(collections),'cards',sum(len(c['cards']) for c in collections),'fields',sum(len(c['fields']) for c in collections),'values',sum(len(c['values']) for c in collections),'bytes',p.stat().st_size)
for c in collections: print(c['creationOrder'],c['name'],c['fields'][0]['type'],len(c['cards']),len(c['fields']),len(c['values']),c['archived'])
